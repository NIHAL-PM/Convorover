const ROVER_SPEED_MPS = 2.6;
const STORAGE_URL_KEY = 'campus_rover_api_base';

export const DEFAULT_PICKUP = {
  label: 'Nilgiri College Main Gate',
  subtitle: 'College Road, Mattannur',
  lat: 11.9306,
  lon: 75.5681,
};

export const CAMPUS_LANDMARKS = [
  {
    id: 'main-gate',
    label: 'Nilgiri College Main Gate',
    subtitle: 'College Road, Mattannur',
    lat: 11.9306,
    lon: 75.5681,
  },
  {
    id: 'academic-plaza',
    label: 'Academic Block Plaza',
    subtitle: 'North Courtyard Entrance',
    lat: 11.93135,
    lon: 75.56895,
  },
  {
    id: 'robotics-lab',
    label: 'Engineering & Robotics Lab',
    subtitle: 'East Innovation Wing',
    lat: 11.93015,
    lon: 75.5694,
  },
  {
    id: 'central-library',
    label: 'Central Library Steps',
    subtitle: 'West Pedestrian Walkway',
    lat: 11.92975,
    lon: 75.56745,
  },
];

export function getSavedApiBase() {
  try {
    const saved = window.localStorage.getItem(STORAGE_URL_KEY);
    return saved && saved.trim() ? saved.trim().replace(/\/+$/, '') : window.location.origin;
  } catch {
    return window.location.origin;
  }
}

export function setSavedApiBase(url) {
  try {
    const cleaned = (url || '').trim().replace(/\/+$/, '');
    if (!cleaned || cleaned === window.location.origin) {
      window.localStorage.removeItem(STORAGE_URL_KEY);
    } else {
      window.localStorage.setItem(STORAGE_URL_KEY, cleaned);
    }
  } catch {
    // ignore storage errors
  }
}

export function haversineMeters(lat1, lon1, lat2, lon2) {
  const R = 6371000;
  const toRad = (deg) => (deg * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

export function computeBearingDeg(lat1, lon1, lat2, lon2) {
  const toRad = (d) => (d * Math.PI) / 180;
  const toDeg = (r) => (r * 180) / Math.PI;
  const y = Math.sin(toRad(lon2 - lon1)) * Math.cos(toRad(lat2));
  const x =
    Math.cos(toRad(lat1)) * Math.sin(toRad(lat2)) -
    Math.sin(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.cos(toRad(lon2 - lon1));
  return (toDeg(Math.atan2(y, x)) + 360) % 360;
}

export async function reverseGeocodePickup(lat, lon) {
  // Check proximity to known campus landmarks first (< 35m)
  for (const spot of CAMPUS_LANDMARKS) {
    if (haversineMeters(lat, lon, spot.lat, spot.lon) <= 35) {
      return { label: spot.label, subtitle: spot.subtitle, source: 'campus' };
    }
  }

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 2400);
  try {
    const url = `https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=${lat.toFixed(6)}&lon=${lon.toFixed(6)}&zoom=18`;
    const res = await fetch(url, {
      headers: { Accept: 'application/json' },
      signal: controller.signal,
    });
    if (!res.ok) throw new Error('Nominatim error');
    const json = await res.json();
    const addr = json.address || {};
    const primary =
      json.name ||
      addr.amenity ||
      addr.building ||
      addr.road ||
      addr.pedestrian ||
      addr.neighbourhood ||
      'Selected Map Location';
    const areaParts = [
      addr.road && addr.road !== primary ? addr.road : null,
      addr.suburb || addr.village || addr.town || addr.city || null,
    ].filter(Boolean);
    return {
      label: primary,
      subtitle: areaParts.join(', ') || `${lat.toFixed(5)}, ${lon.toFixed(5)}`,
      source: 'nominatim',
    };
  } catch {
    return {
      label: 'Pinned Pickup Spot',
      subtitle: `${lat.toFixed(5)}, ${lon.toFixed(5)}`,
      source: 'coords',
    };
  } finally {
    clearTimeout(timer);
  }
}

function generateTripPin() {
  return String(Math.floor(1000 + Math.random() * 9000));
}

function createInitialSimState(pickup = DEFAULT_PICKUP) {
  const startLat = pickup.lat - 0.0033;
  const startLon = pickup.lon - 0.0023;
  return {
    pickupLat: pickup.lat,
    pickupLon: pickup.lon,
    pickupLabel: pickup.label,
    roverLat: startLat,
    roverLon: startLon,
    initialDistM: Math.max(
      1,
      Math.round(haversineMeters(startLat, startLon, pickup.lat, pickup.lon)),
    ),
    headingDeg: computeBearingDeg(startLat, startLon, pickup.lat, pickup.lon),
    bookingActive: false,
    photoUploaded: false,
    landmarkSimilarity: 0.0,
    lastTickMs: Date.now(),
    state: 'Idle',
    boardingPin: generateTripPin(),
    batteryPct: 88,
  };
}

let simState = createInitialSimState();

function stepSimulation() {
  const now = Date.now();
  const dtSec = Math.min(4, Math.max(0.2, (now - simState.lastTickMs) / 1000));
  simState.lastTickMs = now;

  const dist = haversineMeters(
    simState.roverLat,
    simState.roverLon,
    simState.pickupLat,
    simState.pickupLon,
  );
  simState.headingDeg = computeBearingDeg(
    simState.roverLat,
    simState.roverLon,
    simState.pickupLat,
    simState.pickupLon,
  );

  if (!simState.bookingActive) {
    return {
      rover_lat: simState.roverLat,
      rover_lon: simState.roverLon,
      heading_deg: Math.round(simState.headingDeg),
      distance_m: Math.round(dist),
      initial_distance_m: simState.initialDistM,
      eta_sec: simState.state === 'Arrived' ? 0 : Math.round(dist / ROVER_SPEED_MPS),
      state: simState.state === 'Arrived' ? 'Arrived' : 'Idle',
      landmark_similarity: simState.landmarkSimilarity,
      booking_active: false,
      boarding_pin: simState.boardingPin,
      battery_pct: simState.batteryPct,
    };
  }

  const stepDist = ROVER_SPEED_MPS * dtSec * 3.1;
  if (dist <= 6) {
    simState.roverLat = simState.pickupLat;
    simState.roverLon = simState.pickupLon;
    simState.bookingActive = false;
    simState.state = 'Arrived';
    simState.landmarkSimilarity = simState.photoUploaded ? 0.96 : 0.74;

    return {
      rover_lat: simState.roverLat,
      rover_lon: simState.roverLon,
      heading_deg: Math.round(simState.headingDeg),
      distance_m: 0,
      initial_distance_m: simState.initialDistM,
      eta_sec: 0,
      state: 'Arrived',
      landmark_similarity: simState.landmarkSimilarity,
      booking_active: false,
      boarding_pin: simState.boardingPin,
      battery_pct: simState.batteryPct,
    };
  }

  const fraction = Math.min(1, stepDist / dist);
  simState.roverLat += (simState.pickupLat - simState.roverLat) * fraction;
  simState.roverLon += (simState.pickupLon - simState.roverLon) * fraction;

  const newDist = Math.max(
    0,
    haversineMeters(
      simState.roverLat,
      simState.roverLon,
      simState.pickupLat,
      simState.pickupLon,
    ),
  );

  if (newDist <= 60) {
    simState.state = 'Verifying Landmark';
    simState.landmarkSimilarity = simState.photoUploaded
      ? Math.min(0.95, 0.78 + (60 - newDist) * 0.003)
      : 0.44;
  } else {
    simState.state = 'En Route';
    simState.landmarkSimilarity = simState.photoUploaded ? 0.71 : 0.0;
  }

  return {
    rover_lat: simState.roverLat,
    rover_lon: simState.roverLon,
    heading_deg: Math.round(simState.headingDeg),
    distance_m: Math.round(newDist),
    initial_distance_m: simState.initialDistM,
    eta_sec: Math.max(1, Math.round(newDist / (ROVER_SPEED_MPS * 3.1))),
    state: simState.state,
    landmark_similarity: Number(simState.landmarkSimilarity.toFixed(2)),
    booking_active: true,
    boarding_pin: simState.boardingPin,
    battery_pct: simState.batteryPct,
  };
}

export function resetDemoSimulation(pickup) {
  const prevPhoto = simState.photoUploaded;
  const prevSim = simState.landmarkSimilarity;
  simState = createInitialSimState(pickup);
  simState.photoUploaded = prevPhoto;
  simState.landmarkSimilarity = prevPhoto ? prevSim : 0;
  return stepSimulation();
}

export function syncDemoPickup(pickup) {
  simState.pickupLat = pickup.lat;
  simState.pickupLon = pickup.lon;
  simState.pickupLabel = pickup.label;
  if (!simState.bookingActive && simState.state === 'Idle') {
    simState.roverLat = pickup.lat - 0.0033;
    simState.roverLon = pickup.lon - 0.0023;
    simState.initialDistM = Math.max(
      1,
      Math.round(
        haversineMeters(simState.roverLat, simState.roverLon, pickup.lat, pickup.lon),
      ),
    );
  }
}

async function fetchJsonWithTimeout(url, options = {}, timeoutMs = 2400) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  const startedAt = performance.now();
  try {
    const response = await fetch(url, {
      ...options,
      signal: controller.signal,
    });
    const contentType = response.headers.get('content-type') || '';
    if (!response.ok || !contentType.includes('application/json')) {
      throw new Error(`HTTP ${response.status}`);
    }
    const json = await response.json();
    return { json, latencyMs: Math.round(performance.now() - startedAt) };
  } finally {
    clearTimeout(timer);
  }
}

export async function fetchRoverStatus(pickup, apiBase = getSavedApiBase()) {
  try {
    const { json, latencyMs } = await fetchJsonWithTimeout(`${apiBase}/status`);
    return {
      mode: 'live',
      latencyMs,
      data: {
        ...json,
        heading_deg:
          json.heading_deg ??
          Math.round(
            computeBearingDeg(json.rover_lat, json.rover_lon, pickup.lat, pickup.lon),
          ),
      },
    };
  } catch {
    syncDemoPickup(pickup);
    return { mode: 'demo', latencyMs: null, data: stepSimulation() };
  }
}

export async function bookRoverRide(
  { label, lat, lon },
  forceDemo = false,
  apiBase = getSavedApiBase(),
) {
  if (!forceDemo) {
    try {
      const { json } = await fetchJsonWithTimeout(
        `${apiBase}/book`,
        {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ label, lat, lon }),
        },
        3500,
      );
      return { mode: 'live', data: json };
    } catch {
      // Fallback to simulation when FastAPI is unreachable
    }
  }

  simState.pickupLabel = label;
  simState.pickupLat = lat;
  simState.pickupLon = lon;
  if (simState.state === 'Arrived') {
    simState.roverLat = lat - 0.0033;
    simState.roverLon = lon - 0.0023;
  }
  simState.initialDistM = Math.max(
    1,
    Math.round(haversineMeters(simState.roverLat, simState.roverLon, lat, lon)),
  );
  simState.boardingPin = generateTripPin();
  simState.bookingActive = true;
  simState.state = 'En Route';
  simState.lastTickMs = Date.now();
  return { mode: 'demo', data: stepSimulation() };
}

export async function cancelRoverRide(pickup, forceDemo = false, apiBase = getSavedApiBase()) {
  if (!forceDemo) {
    try {
      const { json } = await fetchJsonWithTimeout(
        `${apiBase}/cancel`,
        { method: 'POST' },
        2500,
      );
      return { mode: 'live', data: json };
    } catch {
      // Fall back to resetting local state
    }
  }
  return { mode: 'demo', data: resetDemoSimulation(pickup) };
}

export async function uploadPickupPhoto(
  blob,
  forceDemo = false,
  apiBase = getSavedApiBase(),
) {
  if (!forceDemo) {
    try {
      const formData = new FormData();
      formData.append('file', blob, 'pickup_verification.jpg');
      const { json } = await fetchJsonWithTimeout(
        `${apiBase}/upload_pickup_photo`,
        {
          method: 'POST',
          body: formData,
        },
        5500,
      );
      return { mode: 'live', data: json };
    } catch {
      // Fallback to local verification state
    }
  }

  simState.photoUploaded = true;
  simState.landmarkSimilarity = simState.bookingActive ? 0.91 : 0.95;
  return {
    mode: 'demo',
    data: {
      ok: true,
      bytes: blob?.size || 0,
      landmark_similarity: simState.landmarkSimilarity,
    },
  };
}
