#include <Arduino.h>
#include <WiFi.h>
#include <ArduinoWebsockets.h>

using namespace websockets;

// --- Pin Map (30-pin ESP32 -> L298N) ---
const int PIN_ENA = 14;  // D14 -> L298N ENA (outer prong, jumper removed)
const int PIN_IN1 = 27;  // D27 -> L298N IN1
const int PIN_IN2 = 26;  // D26 -> L298N IN2
const int PIN_IN3 = 25;  // D25 -> L298N IN3
const int PIN_IN4 = 33;  // D33 -> L298N IN4
const int PIN_ENB = 32;  // D32 -> L298N ENB (outer prong, jumper removed)

// --- Motor Direction & Safety Settings ---
const bool INVERT_LEFT  = true;   // Set false if left motor now goes forward
const bool INVERT_RIGHT = true;   // Set false if right motor now goes forward
const unsigned long WATCHDOG_TIMEOUT_MS = 500;
const int MAX_SAFE_PWM = 200;

// --- Wi-Fi & WebSocket Settings ---
const char* WIFI_SSID = "Nihal";
const char* WIFI_PASS = "1234567845";
const char* WS_URL    = "ws://YOUR_SERVER_IP:8000/ws/motor";  // Update IP/host when server is ready

WebsocketsClient wsClient;
unsigned long lastCmdMs = 0;
bool watchdogStopped = true;
String serialLine = "";

void applyMotorSide(int pwm, int pinPwm, int pinA, int pinB) {
  pwm = constrain(pwm, -MAX_SAFE_PWM, MAX_SAFE_PWM);
  if (pwm > 0) {
    digitalWrite(pinA, HIGH);
    digitalWrite(pinB, LOW);
    analogWrite(pinPwm, pwm);
  } else if (pwm < 0) {
    digitalWrite(pinA, LOW);
    digitalWrite(pinB, HIGH);
    analogWrite(pinPwm, -pwm);
  } else {
    digitalWrite(pinA, LOW);
    digitalWrite(pinB, LOW);
    analogWrite(pinPwm, 0);
  }
}

void setMotors(int leftPwm, int rightPwm) {
  int adjLeft  = INVERT_LEFT  ? -leftPwm  : leftPwm;
  int adjRight = INVERT_RIGHT ? -rightPwm : rightPwm;
  applyMotorSide(adjLeft,  PIN_ENA, PIN_IN1, PIN_IN2);
  applyMotorSide(adjRight, PIN_ENB, PIN_IN3, PIN_IN4);
}

void stopMotors() {
  setMotors(0, 0);
}

bool parseAndApplyCommand(const String& raw) {
  String s = raw;
  s.trim();
  int commaIdx = s.indexOf(',');
  if (commaIdx < 0) return false;

  int leftVal  = s.substring(0, commaIdx).toInt();
  int rightVal = s.substring(commaIdx + 1).toInt();

  setMotors(leftVal, rightVal);
  lastCmdMs = millis();
  watchdogStopped = false;
  return true;
}

void connectWiFiAndWs() {
  if (String(WIFI_SSID).length() == 0 || String(WIFI_SSID) == "YOUR_WIFI_SSID") return;

  if (WiFi.status() != WL_CONNECTED) {
    static unsigned long lastWifiTry = 0;
    static unsigned long lastWifiLog = 0;
    if (millis() - lastWifiTry > 3000) {
      lastWifiTry = millis();
      WiFi.begin(WIFI_SSID, WIFI_PASS);
    }
    if (millis() - lastWifiLog > 3000) {
      lastWifiLog = millis();
      Serial.print("Connecting to Wi-Fi SSID: ");
      Serial.println(WIFI_SSID);
    }
    return;
  }

  static bool printedIp = false;
  if (!printedIp) {
    Serial.print("Wi-Fi connected! ESP32 IP: ");
    Serial.println(WiFi.localIP());
    printedIp = true;
  }

  if (String(WS_URL).indexOf("YOUR_SERVER_IP") < 0 && !wsClient.available()) {
    static unsigned long lastWsTry = 0;
    if (millis() - lastWsTry > 2000) {
      lastWsTry = millis();
      wsClient.connect(WS_URL);
    }
  }
}

void setup() {
  Serial.begin(115200);

  pinMode(PIN_ENA, OUTPUT);
  pinMode(PIN_IN1, OUTPUT);
  pinMode(PIN_IN2, OUTPUT);
  pinMode(PIN_IN3, OUTPUT);
  pinMode(PIN_IN4, OUTPUT);
  pinMode(PIN_ENB, OUTPUT);
  stopMotors();

  if (String(WIFI_SSID).length() > 0 && String(WIFI_SSID) != "YOUR_WIFI_SSID") {
    WiFi.mode(WIFI_STA);
    WiFi.begin(WIFI_SSID, WIFI_PASS);
    wsClient.onMessage([](WebsocketsMessage message) {
      if (!parseAndApplyCommand(message.data())) {
        Serial.println("Ignored malformed WS payload");
      }
    });
  }

  Serial.println("ESP32 Rover ready. Send 'left,right' e.g. 150,150 (500ms watchdog active).");
}

void loop() {
  // 1. Read USB Serial commands (e.g. "150,150\n")
  while (Serial.available() > 0) {
    char c = (char)Serial.read();
    if (c == '\n' || c == '\r') {
      if (serialLine.length() > 0) {
        if (!parseAndApplyCommand(serialLine)) {
          Serial.println("Invalid format. Use left,right (e.g. 150,-150)");
        }
        serialLine = "";
      }
    } else {
      serialLine += c;
    }
  }

  // 2. Poll Wi-Fi & WebSocket
  connectWiFiAndWs();
  if (wsClient.available()) {
    wsClient.poll();
  }

  // 3. 500 ms watchdog failsafe
  if (!watchdogStopped && (millis() - lastCmdMs > WATCHDOG_TIMEOUT_MS)) {
    stopMotors();
    watchdogStopped = true;
    Serial.println("WATCHDOG: >500ms without command -> motors stopped");
  }
}