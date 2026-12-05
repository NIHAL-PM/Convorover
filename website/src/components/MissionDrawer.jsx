import React, { useEffect, useState } from 'react';
import {
  Activity,
  BatteryCharging,
  Check,
  MapPin,
  Radio,
  RefreshCw,
  Server,
  ShieldCheck,
  X,
} from 'lucide-react';
import { CAMPUS_LANDMARKS, getSavedApiBase, setSavedApiBase } from '../api/roverApi';

export default function MissionDrawer({
  open,
  initialTab = 'campus',
  apiMode,
  latencyMs,
  statusData,
  events,
  onSelectLandmark,
  onTestConnection,
  onResetTrip,
  onClose,
}) {
  const [tab, setTab] = useState(initialTab);
  const [apiInput, setApiInput] = useState(() => getSavedApiBase());
  const [savedNotice, setSavedNotice] = useState('');

  useEffect(() => {
    if (open) {
      setTab(initialTab);
    }
  }, [open, initialTab]);

  if (!open) return null;

  const handleSaveEndpoint = async (e) => {
    e.preventDefault();
    setSavedApiBase(apiInput);
    const result = await onTestConnection();
    setSavedNotice(
      result.mode === 'live'
        ? `Connected (${result.latencyMs ?? 0} ms)`
        : 'Backend unreachable · Demo simulation active',
    );
    setTimeout(() => setSavedNotice(''), 3200);
  };

  return (
    <div className="editor-backdrop" role="dialog" aria-modal="true" aria-label="Mission Control">
      <div className="drawer-card">
        <div className="editor-header">
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <div className="drawer-badge-icon">
              <Radio size={15} />
            </div>
            <div>
              <h2 className="editor-title" style={{ fontSize: 15.5 }}>
                Rover Dispatch Console
              </h2>
              <div style={{ fontSize: 11, color: '#64748b', fontWeight: 600 }}>
                {apiMode === 'live'
                  ? `Connected · ${latencyMs ?? 12} ms`
                  : 'Standalone Demo Simulation'}
              </div>
            </div>
          </div>

          <button
            type="button"
            className="hud-circle-btn"
            style={{ width: 34, height: 34 }}
            onClick={onClose}
            aria-label="Close console"
          >
            <X size={16} />
          </button>
        </div>

        <div className="drawer-tabs">
          <button
            type="button"
            className={`drawer-tab ${tab === 'campus' ? 'drawer-tab--active' : ''}`}
            onClick={() => setTab('campus')}
          >
            Campus Spots
          </button>
          <button
            type="button"
            className={`drawer-tab ${tab === 'events' ? 'drawer-tab--active' : ''}`}
            onClick={() => setTab('events')}
          >
            Activity ({events.length})
          </button>
          <button
            type="button"
            className={`drawer-tab ${tab === 'server' ? 'drawer-tab--active' : ''}`}
            onClick={() => setTab('server')}
          >
            Rover API
          </button>
        </div>

        {tab === 'campus' && (
          <div className="drawer-section">
            <div className="drawer-landmark-list">
              {CAMPUS_LANDMARKS.map((spot) => (
                <button
                  key={spot.id}
                  type="button"
                  className="drawer-landmark-item"
                  onClick={() => {
                    onSelectLandmark(spot);
                    onClose();
                  }}
                >
                  <span className="pickup-card-icon">
                    <MapPin size={15} />
                  </span>
                  <span style={{ flex: 1, minWidth: 0, textAlign: 'left' }}>
                    <div className="pickup-card-title">{spot.label}</div>
                    <div className="pickup-card-subtitle">{spot.subtitle}</div>
                  </span>
                  <span className="pickup-card-coords">
                    {spot.lat.toFixed(4)}, {spot.lon.toFixed(4)}
                  </span>
                </button>
              ))}
            </div>

            <div className="drawer-telemetry-strip">
              <div>
                <ShieldCheck size={14} color="#007bff" />
                <span>Ramp &amp; Step Guard</span>
              </div>
              <div>
                <BatteryCharging size={14} color="#16a34a" />
                <span>Battery {statusData.battery_pct ?? 88}%</span>
              </div>
              <button
                type="button"
                className="drawer-mini-reset"
                onClick={() => {
                  onResetTrip();
                  onClose();
                }}
              >
                <RefreshCw size={12} />
                <span>Reset Demo</span>
              </button>
            </div>
          </div>
        )}

        {tab === 'events' && (
          <div className="drawer-section">
            <div className="drawer-events-list">
              {events.map((ev) => (
                <div key={ev.id} className="drawer-event-row">
                  <Activity size={14} color="#007bff" style={{ flexShrink: 0, marginTop: 2 }} />
                  <div style={{ flex: 1, minWidth: 0 }}>
                    <div style={{ fontSize: 12.5, fontWeight: 700, color: '#0b0f17' }}>
                      {ev.title}
                    </div>
                    <div style={{ fontSize: 11, color: '#64748b' }}>{ev.detail}</div>
                  </div>
                  <span className="pickup-card-coords">{ev.time}</span>
                </div>
              ))}
            </div>
          </div>
        )}

        {tab === 'server' && (
          <form className="drawer-section" onSubmit={handleSaveEndpoint}>
            <div className="editor-field">
              <label htmlFor="api-base-input">FastAPI Rover Server Origin</label>
              <input
                id="api-base-input"
                type="url"
                value={apiInput}
                onChange={(e) => setApiInput(e.target.value)}
                placeholder="http://127.0.0.1:8000"
              />
            </div>

            <div className="drawer-json-preview">
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginBottom: 4 }}>
                <Server size={12} color="#38bdf8" />
                <span>GET /status payload</span>
              </div>
              <pre>{JSON.stringify(statusData, null, 2)}</pre>
            </div>

            {savedNotice && (
              <div style={{ fontSize: 11.5, fontWeight: 700, color: '#0369a1' }}>
                {savedNotice}
              </div>
            )}

            <div className="editor-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => {
                  setApiInput(window.location.origin);
                  setSavedApiBase(window.location.origin);
                }}
              >
                Use Same Origin
              </button>
              <button type="submit" className="btn-primary-dark">
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                  <Check size={14} />
                  Test &amp; Apply
                </span>
              </button>
            </div>
          </form>
        )}
      </div>
    </div>
  );
}
