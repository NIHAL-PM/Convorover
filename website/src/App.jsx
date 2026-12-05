import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Activity,
  Bell,
  Camera,
  CheckCircle2,
  ChevronRight,
  Crosshair,
  LayoutGrid,
  MapPin,
  Navigation,
  Radio,
  ShieldCheck,
  Zap,
} from 'lucide-react';
import CampusMap from './components/CampusMap';
import SlideToSummon from './components/SlideToSummon';
import PickupCameraView from './components/PickupCameraView';
import MissionDrawer from './components/MissionDrawer';
import roverStudioImg from './assets/campus_rover.jpg';
import {
  CAMPUS_LANDMARKS,
  DEFAULT_PICKUP,
  bookRoverRide,
  cancelRoverRide,
  fetchRoverStatus,
  haversineMeters,
  resetDemoSimulation,
  reverseGeocodePickup,
  uploadPickupPhoto,
} from './api/roverApi';

function formatEta(etaSec, state) {
  if (state === 'Arrived' || etaSec <= 0) return 'Arrived';
  if (etaSec < 60) return `${etaSec} sec`;
  const mins = Math.max(1, Math.round(etaSec / 60));
  return `${mins} min`;
}

function formatDistance(distanceMeters) {
  if (distanceMeters >= 1000) {
    return `${(distanceMeters / 1000).toFixed(2)} km`;
  }
  return `${Math.round(distanceMeters)} m`;
}

function formatClockTime() {
  return new Date().toLocaleTimeString([], {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export default function App() {
  const [view, setView] = useState('map'); // 'map' | 'camera'
  const [pickup, setPickup] = useState(DEFAULT_PICKUP);
  const [userPinnedManually, setUserPinnedManually] = useState(false);
  const [accuracyMeters, setAccuracyMeters] = useState(3);
  const [gpsStatus, setGpsStatus] = useState('campus'); // 'live' | 'campus'
  const [recenterNonce, setRecenterNonce] = useState(1);

  const [apiMode, setApiMode] = useState('demo'); // 'live' | 'demo'
  const [latencyMs, setLatencyMs] = useState(null);
  const [statusData, setStatusData] = useState(() => ({
    rover_lat: DEFAULT_PICKUP.lat - 0.0033,
    rover_lon: DEFAULT_PICKUP.lon - 0.0023,
    heading_deg: 34,
    distance_m: Math.round(
      haversineMeters(
        DEFAULT_PICKUP.lat - 0.0033,
        DEFAULT_PICKUP.lon - 0.0023,
        DEFAULT_PICKUP.lat,
        DEFAULT_PICKUP.lon,
      ),
    ),
    initial_distance_m: 444,
    eta_sec: 120,
    state: 'Idle',
    landmark_similarity: 0,
    booking_active: false,
    boarding_pin: '4829',
    battery_pct: 88,
  }));

  const [submittingBook, setSubmittingBook] = useState(false);
  const [photoVerified, setPhotoVerified] = useState(false);
  const [photoPreviewUrl, setPhotoPreviewUrl] = useState('');
  const [editingPickup, setEditingPickup] = useState(false);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerTab, setDrawerTab] = useState('campus');
  const [unreadAlerts, setUnreadAlerts] = useState(false);

  const [draftLabel, setDraftLabel] = useState(DEFAULT_PICKUP.label);
  const [draftSubtitle, setDraftSubtitle] = useState(DEFAULT_PICKUP.subtitle);
  const [draftLat, setDraftLat] = useState(String(DEFAULT_PICKUP.lat));
  const [draftLon, setDraftLon] = useState(String(DEFAULT_PICKUP.lon));

  const [events, setEvents] = useState(() => [
    {
      id: 'init-1',
      title: 'Campus Rover Ready',
      detail: 'Ramp & Step Guard initialized at Nilgiri Campus.',
      time: formatClockTime(),
    },
  ]);

  const userManualRef = useRef(userPinnedManually);
  userManualRef.current = userPinnedManually;
  const lastStateRef = useRef('Idle');
  const geocodeReqRef = useRef(0);

  const pushEvent = useCallback((title, detail, markUnread = true) => {
    setEvents((prev) => [
      { id: `${Date.now()}-${Math.random()}`, title, detail, time: formatClockTime() },
      ...prev.slice(0, 14),
    ]);
    if (markUnread) setUnreadAlerts(true);
  }, []);

  const applyGeocodedLabel = useCallback(async (lat, lon) => {
    const reqId = ++geocodeReqRef.current;
    const resolved = await reverseGeocodePickup(lat, lon);
    if (reqId !== geocodeReqRef.current) return;
    setPickup((prev) => ({
      ...prev,
      label: resolved.label,
      subtitle: resolved.subtitle,
    }));
  }, []);

  // Live Browser Geolocation API with silent fallback to Campus defaults
  useEffect(() => {
    if (!navigator.geolocation) return undefined;

    let loggedFirstLock = false;
    const handlePos = (pos) => {
      const { latitude, longitude, accuracy } = pos.coords;
      const acc = Math.max(2, Math.round(accuracy || 4));
      setAccuracyMeters(acc);
      setGpsStatus('live');

      if (!userManualRef.current) {
        const nextLat = Number(latitude.toFixed(6));
        const nextLon = Number(longitude.toFixed(6));
        setPickup((prev) => ({
          ...prev,
          lat: nextLat,
          lon: nextLon,
        }));
        if (!loggedFirstLock) {
          loggedFirstLock = true;
          applyGeocodedLabel(nextLat, nextLon);
          pushEvent('GPS Lock Acquired', `Accuracy ±${acc} m`, false);
        }
      }
    };

    navigator.geolocation.getCurrentPosition(handlePos, () => {}, {
      enableHighAccuracy: true,
      timeout: 6000,
      maximumAge: 10000,
    });

    const watchId = navigator.geolocation.watchPosition(handlePos, () => {}, {
      enableHighAccuracy: true,
      maximumAge: 8000,
      timeout: 10000,
    });

    return () => navigator.geolocation.clearWatch(watchId);
  }, [applyGeocodedLabel, pushEvent]);

  const pollStatusOnce = useCallback(async () => {
    const res = await fetchRoverStatus(pickup);
    setApiMode(res.mode);
    setLatencyMs(res.latencyMs);
    if (res.data) {
      setStatusData(res.data);
      const nextState = res.data.state || 'Idle';
      if (nextState !== lastStateRef.current) {
        lastStateRef.current = nextState;
        if (nextState === 'Verifying Landmark') {
          pushEvent(
            'Rover Verifying Landmark',
            `Comparing approach view (${Math.round((res.data.landmark_similarity || 0.78) * 100)}% match).`,
          );
        } else if (nextState === 'Arrived') {
          pushEvent(
            'Rover Arrived at Pickup',
            `Unlock Code #${res.data.boarding_pin || '4829'} ready.`,
          );
        }
      }
    }
    return res;
  }, [pickup, pushEvent]);

  // 1.5s polling loop
  useEffect(() => {
    let active = true;
    const run = async () => {
      if (!active) return;
      await pollStatusOnce();
    };
    run();
    const interval = setInterval(run, 1500);
    return () => {
      active = false;
      clearInterval(interval);
    };
  }, [pollStatusOnce]);

  const handleRecenterGps = useCallback(() => {
    if (navigator.geolocation) {
      navigator.geolocation.getCurrentPosition(
        (pos) => {
          const { latitude, longitude, accuracy } = pos.coords;
          const nextLat = Number(latitude.toFixed(6));
          const nextLon = Number(longitude.toFixed(6));
          setAccuracyMeters(Math.max(2, Math.round(accuracy || 3)));
          setGpsStatus('live');
          setUserPinnedManually(false);
          setPickup((prev) => ({ ...prev, lat: nextLat, lon: nextLon }));
          applyGeocodedLabel(nextLat, nextLon);
          setRecenterNonce((n) => n + 1);
        },
        () => {
          setRecenterNonce((n) => n + 1);
        },
        { enableHighAccuracy: true, timeout: 4500 },
      );
    } else {
      setRecenterNonce((n) => n + 1);
    }
  }, [applyGeocodedLabel]);

  const handleMapPickupSelect = useCallback(
    (lat, lon) => {
      const nextLat = Number(lat.toFixed(6));
      const nextLon = Number(lon.toFixed(6));
      setUserPinnedManually(true);
      setPickup({
        label: 'Resolving Location...',
        subtitle: `${nextLat.toFixed(5)}, ${nextLon.toFixed(5)}`,
        lat: nextLat,
        lon: nextLon,
      });
      applyGeocodedLabel(nextLat, nextLon);
      pushEvent('Pickup Pin Moved', `${nextLat.toFixed(5)}, ${nextLon.toFixed(5)}`, false);
    },
    [applyGeocodedLabel, pushEvent],
  );

  const handleSelectLandmark = useCallback(
    (spot) => {
      setUserPinnedManually(true);
      setPickup({
        label: spot.label,
        subtitle: spot.subtitle,
        lat: spot.lat,
        lon: spot.lon,
      });
      setRecenterNonce((n) => n + 1);
      pushEvent('Campus Spot Selected', spot.label, false);
    },
    [pushEvent],
  );

  const handleSummon = async () => {
    setSubmittingBook(true);
    try {
      const res = await bookRoverRide(pickup, apiMode === 'demo');
      setApiMode(res.mode);
      if (res.data) {
        setStatusData(res.data);
        lastStateRef.current = res.data.state || 'En Route';
      }
      setRecenterNonce((n) => n + 1);
      pushEvent('Rover Dispatched', `Target: ${pickup.label}`);
    } finally {
      setSubmittingBook(false);
    }
  };

  const handleCancelTrip = async () => {
    const res = await cancelRoverRide(pickup, apiMode === 'demo');
    setApiMode(res.mode);
    if (res.data) {
      setStatusData(res.data);
      lastStateRef.current = res.data.state || 'Idle';
    }
    setRecenterNonce((n) => n + 1);
    pushEvent('Dispatch Cancelled', 'Rover returned to standby.');
  };

  const handleResetTrip = () => {
    const next = resetDemoSimulation(pickup);
    setStatusData(next);
    lastStateRef.current = 'Idle';
    setRecenterNonce((n) => n + 1);
    pushEvent('Session Reset', 'Ready for next campus dispatch.', false);
  };

  const handleUploadPhoto = async (blob, previewUrl, qualityStats) => {
    const res = await uploadPickupPhoto(blob, apiMode === 'demo');
    setApiMode(res.mode);
    setPhotoVerified(true);
    setPhotoPreviewUrl(previewUrl);
    if (res.data?.landmark_similarity !== undefined) {
      setStatusData((prev) => ({
        ...prev,
        landmark_similarity: res.data.landmark_similarity,
      }));
    }
    pushEvent(
      'Pickup Photo Verified',
      qualityStats
        ? `${qualityStats.resolution} · ${qualityStats.focusLabel}`
        : `${Math.round((blob?.size || 0) / 1024)} KB attached`,
    );
  };

  const openPickupEditor = () => {
    setDraftLabel(pickup.label);
    setDraftSubtitle(pickup.subtitle || '');
    setDraftLat(String(pickup.lat));
    setDraftLon(String(pickup.lon));
    setEditingPickup(true);
  };

  const savePickupEditor = (e) => {
    e.preventDefault();
    const parsedLat = Number.parseFloat(draftLat);
    const parsedLon = Number.parseFloat(draftLon);
    setUserPinnedManually(true);
    const nextLat = Number.isFinite(parsedLat) ? Number(parsedLat.toFixed(6)) : pickup.lat;
    const nextLon = Number.isFinite(parsedLon) ? Number(parsedLon.toFixed(6)) : pickup.lon;
    setPickup({
      label: draftLabel.trim() || 'Campus Pickup',
      subtitle: draftSubtitle.trim() || `${nextLat.toFixed(5)}, ${nextLon.toFixed(5)}`,
      lat: nextLat,
      lon: nextLon,
    });
    setEditingPickup(false);
    setRecenterNonce((n) => n + 1);
  };

  const roverState = statusData.state || 'Idle';
  const totalDist = Math.max(statusData.initial_distance_m || 440, statusData.distance_m || 1);
  const progressRatio = statusData.booking_active
    ? Math.max(0.06, Math.min(0.98, 1 - (statusData.distance_m || 0) / totalDist))
    : roverState === 'Arrived'
      ? 1
      : 0;

  const headline =
    roverState === 'Arrived'
      ? 'Rover has arrived!'
      : roverState === 'Verifying Landmark'
        ? 'Confirming landmark...'
        : statusData.booking_active
          ? 'Your ride is on the way!'
          : 'Your ride is ready!';

  const subline =
    roverState === 'Arrived'
      ? 'Matched your pickup spot safely'
      : roverState === 'Verifying Landmark'
        ? 'Matching visual curb & campus gate'
        : statusData.booking_active
          ? `Cruising smoothly · ${formatDistance(statusData.distance_m)} out`
          : 'Autonomous campus rover standing by';

  const statusDotClass =
    roverState === 'Arrived'
      ? 'status-dot status-dot--green'
      : statusData.booking_active
        ? 'status-dot status-dot--blue'
        : 'status-dot status-dot--amber';

  return (
    <main className="app-shell">
      {view === 'camera' ? (
        <PickupCameraView
          pickupLabel={pickup.label}
          existingPreviewUrl={photoPreviewUrl}
          onBack={() => setView('map')}
          onUploadPhoto={handleUploadPhoto}
        />
      ) : (
        <section className="map-view" aria-label="Summon and Live ETA Map">
          <div className="map-stage">
            <CampusMap
              pickup={pickup}
              accuracyMeters={accuracyMeters}
              rover={{ lat: statusData.rover_lat, lon: statusData.rover_lon }}
              headingDeg={statusData.heading_deg || 0}
              recenterNonce={recenterNonce}
              onPickupSelect={handleMapPickupSelect}
            />

            <div className="map-hud-overlay">
              <div className="hud-top-bar">
                <button
                  type="button"
                  className="hud-circle-btn"
                  onClick={() => {
                    setDrawerTab('campus');
                    setDrawerOpen(true);
                  }}
                  aria-label="Open campus spots and rover console"
                  title="Campus Spots & Console"
                >
                  <LayoutGrid size={19} />
                </button>

                <button
                  type="button"
                  className="hud-circle-btn"
                  onClick={() => {
                    setUnreadAlerts(false);
                    setDrawerTab('events');
                    setDrawerOpen(true);
                  }}
                  aria-label="Open live dispatch activity"
                  title="Live Activity"
                >
                  <Bell size={19} />
                  {(unreadAlerts || !photoVerified) && (
                    <span
                      className={`hud-badge-dot ${
                        photoVerified ? 'hud-badge-dot--verified' : ''
                      }`}
                    />
                  )}
                </button>
              </div>

              <div className="hud-pills-row">
                <button
                  type="button"
                  className={`demo-pill-btn ${
                    apiMode === 'live' ? 'demo-pill-btn--live' : 'demo-pill-btn--sim'
                  }`}
                  onClick={() => {
                    setDrawerTab('server');
                    setDrawerOpen(true);
                  }}
                  title="Inspect Rover FastAPI connection"
                >
                  <Radio size={12} />
                  <span>
                    {apiMode === 'live'
                      ? `Live API · ${latencyMs ?? 12}ms`
                      : 'Demo Sim · Tap for API'}
                  </span>
                </button>

                <button
                  type="button"
                  className="glow-dark-pill"
                  onClick={handleRecenterGps}
                  title="Tap to re-center on GPS"
                >
                  <Navigation size={13} color="#38BDF8" />
                  <span className="gps-pill-text">
                    <span className="gps-pill-label">
                      {gpsStatus === 'live' ? 'GPS Accuracy' : 'Campus Pin'}
                    </span>
                    <span className="gps-pill-value">±{accuracyMeters} m</span>
                  </span>
                  <ChevronRight size={14} color="#94A3B8" />
                </button>
              </div>

              <div className="hud-pickup-row">
                <button
                  type="button"
                  className="pickup-floating-card"
                  onClick={openPickupEditor}
                >
                  <span className="pickup-card-icon">
                    <MapPin size={16} />
                  </span>
                  <span className="pickup-card-body">
                    <div className="pickup-card-title">{pickup.label}</div>
                    <div className="pickup-card-subtitle">
                      {pickup.subtitle || `${pickup.lat.toFixed(5)}, ${pickup.lon.toFixed(5)}`}
                    </div>
                  </span>
                  <ChevronRight size={16} color="#64748B" />
                </button>
              </div>
            </div>
          </div>

          <div className="ride-sheet">
            <div className="sheet-handle" />

            <div className="ride-header">
              <div className="ride-header-left">
                <div
                  className={`ride-wave-badge ${
                    statusData.booking_active ? 'ride-wave-badge--active' : ''
                  }`}
                >
                  <Activity size={21} />
                </div>
                <div style={{ minWidth: 0 }}>
                  <h1 className="ride-title">{headline}</h1>
                  <p className="ride-subtitle">{subline}</p>
                </div>
              </div>

              <button
                type="button"
                className={`verify-chip-btn ${
                  photoVerified ? 'verify-chip-btn--done' : ''
                }`}
                onClick={() => setView('camera')}
              >
                {photoVerified ? <CheckCircle2 size={13} /> : <Camera size={13} />}
                <span>{photoVerified ? 'Verified' : 'Verify Spot'}</span>
              </button>
            </div>

            <div className="metrics-grid">
              <div className="metric-tile">
                <div className="metric-icon-circle">
                  <ShieldCheck size={15} />
                </div>
                <div className="metric-label">Ramp &amp; Step</div>
                <div className="metric-value">Guard Active</div>
              </div>

              <div className="metric-tile">
                <div className="metric-icon-circle">
                  <Zap size={15} />
                </div>
                <div className="metric-label">Arriving in</div>
                <div className="metric-value tabular-nums">
                  {formatEta(statusData.eta_sec, roverState)}
                </div>
              </div>

              <div className="metric-tile">
                <div className="metric-icon-circle">
                  <Crosshair size={15} />
                </div>
                <div className="metric-label">Distance</div>
                <div className="metric-value tabular-nums">
                  {formatDistance(statusData.distance_m)}
                </div>
              </div>
            </div>

            <button
              type="button"
              className="vehicle-status-card"
              onClick={() => setView('camera')}
            >
              <div className="rover-thumb">
                <img
                  src={roverStudioImg}
                  alt="Autonomous Campus Rover"
                  className="rover-thumb-img"
                />
              </div>

              <div className="vehicle-info">
                <div className="vehicle-row-line">
                  <span className={statusDotClass} />
                  <span>Autonomous Campus Rover</span>
                </div>
                <div className="vehicle-sub-line">
                  <span className="status-dot status-dot--green" />
                  <span>{roverState}</span>
                  {statusData.landmark_similarity > 0 ? (
                    <span className="similarity-tag">
                      Match {Math.round(statusData.landmark_similarity * 100)}%
                    </span>
                  ) : (
                    <span
                      className={`similarity-tag ${
                        photoVerified ? 'similarity-tag--ready' : 'similarity-tag--warn'
                      }`}
                    >
                      {photoVerified ? 'Photo Ready' : 'Verify Photo'}
                    </span>
                  )}
                </div>
              </div>

              <ChevronRight size={17} color="#64748B" />
            </button>

            <SlideToSummon
              bookingActive={Boolean(statusData.booking_active)}
              roverState={roverState}
              boardingPin={statusData.boarding_pin}
              progressRatio={progressRatio}
              submitting={submittingBook}
              onSummon={handleSummon}
              onCancel={handleCancelTrip}
              onCompleteRide={handleResetTrip}
            />
          </div>

          {editingPickup && (
            <div className="editor-backdrop" role="dialog" aria-modal="true">
              <form className="editor-card" onSubmit={savePickupEditor}>
                <div className="editor-header">
                  <h2 className="editor-title">Set Pickup Location</h2>
                  <button
                    type="button"
                    className="btn-secondary"
                    style={{ flex: 'unset', height: 32, padding: '0 12px', fontSize: 12 }}
                    onClick={() => setEditingPickup(false)}
                  >
                    Close
                  </button>
                </div>

                <div className="preset-chips-row">
                  {CAMPUS_LANDMARKS.map((preset) => (
                    <button
                      key={preset.id}
                      type="button"
                      className="demo-pill-btn"
                      onClick={() => {
                        setDraftLabel(preset.label);
                        setDraftSubtitle(preset.subtitle);
                        setDraftLat(String(preset.lat));
                        setDraftLon(String(preset.lon));
                      }}
                    >
                      {preset.label.replace('Nilgiri College ', '')}
                    </button>
                  ))}
                </div>

                <div className="editor-field">
                  <label htmlFor="pickup-label-input">Pickup Name</label>
                  <input
                    id="pickup-label-input"
                    type="text"
                    value={draftLabel}
                    onChange={(e) => setDraftLabel(e.target.value)}
                    placeholder="e.g. Nilgiri College Main Gate"
                  />
                </div>

                <div className="editor-field">
                  <label htmlFor="pickup-sub-input">Road / Campus Detail</label>
                  <input
                    id="pickup-sub-input"
                    type="text"
                    value={draftSubtitle}
                    onChange={(e) => setDraftSubtitle(e.target.value)}
                    placeholder="e.g. College Road, Mattannur"
                  />
                </div>

                <div className="editor-coords-grid">
                  <div className="editor-field">
                    <label htmlFor="pickup-lat-input">Latitude</label>
                    <input
                      id="pickup-lat-input"
                      type="number"
                      step="0.000001"
                      value={draftLat}
                      onChange={(e) => setDraftLat(e.target.value)}
                    />
                  </div>
                  <div className="editor-field">
                    <label htmlFor="pickup-lon-input">Longitude</label>
                    <input
                      id="pickup-lon-input"
                      type="number"
                      step="0.000001"
                      value={draftLon}
                      onChange={(e) => setDraftLon(e.target.value)}
                    />
                  </div>
                </div>

                <div className="editor-actions">
                  <button
                    type="button"
                    className="btn-secondary"
                    onClick={() => setEditingPickup(false)}
                  >
                    Cancel
                  </button>
                  <button type="submit" className="btn-primary-dark">
                    Apply Pickup Pin
                  </button>
                </div>
              </form>
            </div>
          )}

          <MissionDrawer
            open={drawerOpen}
            initialTab={drawerTab}
            apiMode={apiMode}
            latencyMs={latencyMs}
            statusData={statusData}
            events={events}
            onSelectLandmark={handleSelectLandmark}
            onTestConnection={pollStatusOnce}
            onResetTrip={handleResetTrip}
            onClose={() => setDrawerOpen(false)}
          />
        </section>
      )}
    </main>
  );
}
