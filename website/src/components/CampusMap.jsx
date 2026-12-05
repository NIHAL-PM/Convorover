import React, { useEffect, useRef, useState } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { Compass, Layers } from 'lucide-react';
import { CAMPUS_LANDMARKS } from '../api/roverApi';

function createRoverHtml(headingDeg = 0) {
  return `
    <div class="rover-marker-container" style="transform: rotate(${headingDeg}deg)">
      <div class="rover-headlight-cone"></div>
      <div class="rover-dot-badge" aria-label="Autonomous Campus Rover">
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 3l5.5 7.5a6.5 6.5 0 1 1-11 0L12 3z" fill="#0f172a" stroke="#38bdf8"/>
          <circle cx="12" cy="14" r="2.3" fill="#38bdf8" stroke="none"/>
        </svg>
      </div>
    </div>
  `;
}

export default function CampusMap({
  pickup,
  accuracyMeters,
  rover,
  headingDeg,
  recenterNonce,
  onPickupSelect,
}) {
  const mapContainerRef = useRef(null);
  const leafletMapRef = useRef(null);
  const pickupMarkerRef = useRef(null);
  const accuracyCircleRef = useRef(null);
  const roverMarkerRef = useRef(null);
  const routeGlowRef = useRef(null);
  const routeLineRef = useRef(null);
  const canvasRef = useRef(null);
  const onPickupSelectRef = useRef(onPickupSelect);

  // Smooth interpolated rover position for 60fps gliding between 1.5s polls
  const animRoverRef = useRef({ lat: rover.lat, lon: rover.lon });
  const targetRoverRef = useRef({ lat: rover.lat, lon: rover.lon });

  const [useCanvasFallback, setUseCanvasFallback] = useState(false);
  const [tilesLoadedCount, setTilesLoadedCount] = useState(0);

  onPickupSelectRef.current = onPickupSelect;
  targetRoverRef.current = { lat: rover.lat, lon: rover.lon };

  // Initialize Leaflet map
  useEffect(() => {
    if (!mapContainerRef.current || leafletMapRef.current) return;

    const map = L.map(mapContainerRef.current, {
      center: [pickup.lat, pickup.lon],
      zoom: 17,
      zoomControl: false,
      attributionControl: true,
    });

    const tileLayer = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; OpenStreetMap',
    });

    let loadedAny = false;
    let errorCount = 0;

    tileLayer.on('tileload', () => {
      loadedAny = true;
      setTilesLoadedCount((c) => c + 1);
    });

    tileLayer.on('tileerror', () => {
      errorCount += 1;
      if (!loadedAny && errorCount >= 3) {
        setUseCanvasFallback(true);
      }
    });

    tileLayer.addTo(map);

    const tileTimeout = setTimeout(() => {
      if (!loadedAny) {
        setUseCanvasFallback(true);
      }
    }, 3600);

    const pickupIcon = L.divIcon({
      className: 'pickup-pin-wrapper',
      html: `
        <div class="pickup-beacon">
          <span class="pickup-pulse-ring"></span>
          <div class="pickup-pin"></div>
        </div>
      `,
      iconSize: [44, 44],
      iconAnchor: [22, 34],
    });

    const roverIcon = L.divIcon({
      className: 'rover-marker-wrapper',
      html: createRoverHtml(headingDeg),
      iconSize: [48, 48],
      iconAnchor: [24, 24],
    });

    const accuracyCircle = L.circle([pickup.lat, pickup.lon], {
      radius: Math.max(4, accuracyMeters),
      color: '#007bff',
      weight: 1.4,
      opacity: 0.4,
      fillColor: '#38bdf8',
      fillOpacity: 0.14,
    }).addTo(map);

    const routeGlow = L.polyline(
      [
        [rover.lat, rover.lon],
        [pickup.lat, pickup.lon],
      ],
      {
        color: '#38bdf8',
        weight: 11,
        opacity: 0.25,
        lineCap: 'round',
      },
    ).addTo(map);

    const routeLine = L.polyline(
      [
        [rover.lat, rover.lon],
        [pickup.lat, pickup.lon],
      ],
      {
        color: '#0066ff',
        weight: 4.5,
        opacity: 0.92,
        dashArray: '10 7',
        lineCap: 'round',
      },
    ).addTo(map);

    const pickupMarker = L.marker([pickup.lat, pickup.lon], {
      icon: pickupIcon,
      draggable: true,
    }).addTo(map);

    pickupMarker.on('dragend', () => {
      const pos = pickupMarker.getLatLng();
      onPickupSelectRef.current(pos.lat, pos.lng);
    });

    const roverMarker = L.marker([rover.lat, rover.lon], {
      icon: roverIcon,
      interactive: false,
    }).addTo(map);

    map.on('click', (e) => {
      onPickupSelectRef.current(e.latlng.lat, e.latlng.lng);
    });

    leafletMapRef.current = map;
    pickupMarkerRef.current = pickupMarker;
    accuracyCircleRef.current = accuracyCircle;
    roverMarkerRef.current = roverMarker;
    routeGlowRef.current = routeGlow;
    routeLineRef.current = routeLine;

    return () => {
      clearTimeout(tileTimeout);
      map.remove();
      leafletMapRef.current = null;
    };
  }, []);

  // Sync pickup pin & accuracy circle
  useEffect(() => {
    pickupMarkerRef.current?.setLatLng([pickup.lat, pickup.lon]);
    accuracyCircleRef.current?.setLatLng([pickup.lat, pickup.lon]);
    accuracyCircleRef.current?.setRadius(Math.max(4, accuracyMeters));
  }, [pickup.lat, pickup.lon, accuracyMeters]);

  // Update rover heading cone when bearing changes
  useEffect(() => {
    if (!roverMarkerRef.current) return;
    roverMarkerRef.current.setIcon(
      L.divIcon({
        className: 'rover-marker-wrapper',
        html: createRoverHtml(headingDeg),
        iconSize: [48, 48],
        iconAnchor: [24, 24],
      }),
    );
  }, [headingDeg]);

  // Smooth 60fps rover interpolation loop for Leaflet + Canvas
  useEffect(() => {
    let rafId;
    const tick = () => {
      const curr = animRoverRef.current;
      const target = targetRoverRef.current;
      curr.lat += (target.lat - curr.lat) * 0.14;
      curr.lon += (target.lon - curr.lon) * 0.14;

      if (roverMarkerRef.current && leafletMapRef.current) {
        roverMarkerRef.current.setLatLng([curr.lat, curr.lon]);
        routeGlowRef.current?.setLatLngs([
          [curr.lat, curr.lon],
          [pickup.lat, pickup.lon],
        ]);
        routeLineRef.current?.setLatLngs([
          [curr.lat, curr.lon],
          [pickup.lat, pickup.lon],
        ]);
      }

      rafId = requestAnimationFrame(tick);
    };

    rafId = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(rafId);
  }, [pickup.lat, pickup.lon]);

  // Re-center map smoothly on pickup + rover
  useEffect(() => {
    const map = leafletMapRef.current;
    if (!map || recenterNonce === 0) return;

    const bounds = L.latLngBounds([
      [pickup.lat, pickup.lon],
      [rover.lat, rover.lon],
    ]);
    if (bounds.isValid()) {
      map.fitBounds(bounds.pad(0.4), { maxZoom: 17, animate: true });
    } else {
      map.setView([pickup.lat, pickup.lon], 17, { animate: true });
    }
  }, [recenterNonce]);

  // Render sunlit architectural local canvas campus map when active
  useEffect(() => {
    if (!useCanvasFallback) return;
    let rafId;
    let startTs = performance.now();

    const drawFrame = (now) => {
      const canvas = canvasRef.current;
      const parent = canvas?.parentElement;
      if (!canvas || !parent) return;

      const dpr = window.devicePixelRatio || 1;
      const width = parent.clientWidth || 380;
      const height = parent.clientHeight || 360;
      if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
        canvas.width = Math.round(width * dpr);
        canvas.height = Math.round(height * dpr);
      }

      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

      // Sunlit silver-blue architectural terrain
      const bgGrad = ctx.createLinearGradient(0, 0, width, height);
      bgGrad.addColorStop(0, '#eef3fa');
      bgGrad.addColorStop(0.6, '#e7eef8');
      bgGrad.addColorStop(1, '#dce7f5');
      ctx.fillStyle = bgGrad;
      ctx.fillRect(0, 0, width, height);

      // Subtle architectural water canal / edge on right
      ctx.fillStyle = 'rgba(147, 197, 253, 0.35)';
      ctx.beginPath();
      ctx.moveTo(width * 0.88, 0);
      ctx.quadraticCurveTo(width * 0.81, height * 0.45, width * 0.94, height);
      ctx.lineTo(width, height);
      ctx.lineTo(width, 0);
      ctx.closePath();
      ctx.fill();

      // Landscaped campus lawns
      ctx.fillStyle = '#dceee0';
      ctx.beginPath();
      ctx.roundRect(width * 0.06, height * 0.14, width * 0.32, height * 0.28, 22);
      ctx.roundRect(width * 0.56, height * 0.53, width * 0.28, height * 0.26, 22);
      ctx.fill();

      // Shaded 3D-style architectural building footprints
      const drawBuilding = (x, y, w, h, label) => {
        ctx.fillStyle = 'rgba(15, 23, 42, 0.08)';
        ctx.beginPath();
        ctx.roundRect(x + 4, y + 6, w, h, 10);
        ctx.fill();

        ctx.fillStyle = '#f8fafc';
        ctx.strokeStyle = '#cbd5e1';
        ctx.lineWidth = 1.2;
        ctx.beginPath();
        ctx.roundRect(x, y, w, h, 10);
        ctx.fill();
        ctx.stroke();

        if (label) {
          ctx.fillStyle = '#64748b';
          ctx.font = '600 9.5px "Plus Jakarta Sans", sans-serif';
          ctx.fillText(label, x + 8, y + h / 2 + 3);
        }
      };

      drawBuilding(width * 0.1, height * 0.57, width * 0.24, height * 0.18, 'Robotics');
      drawBuilding(width * 0.57, height * 0.15, width * 0.25, height * 0.19, 'Academic');
      drawBuilding(width * 0.14, height * 0.21, width * 0.18, height * 0.13, 'Library');

      // Paved campus avenues with subtle curbs
      ctx.strokeStyle = '#cbd5e1';
      ctx.lineWidth = 20;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(width * 0.08, height * 0.88);
      ctx.quadraticCurveTo(width * 0.35, height * 0.64, width * 0.5, height * 0.48);
      ctx.quadraticCurveTo(width * 0.66, height * 0.32, width * 0.84, height * 0.14);
      ctx.moveTo(width * 0.06, height * 0.46);
      ctx.lineTo(width * 0.86, height * 0.48);
      ctx.stroke();

      ctx.strokeStyle = '#ffffff';
      ctx.lineWidth = 16;
      ctx.beginPath();
      ctx.moveTo(width * 0.08, height * 0.88);
      ctx.quadraticCurveTo(width * 0.35, height * 0.64, width * 0.5, height * 0.48);
      ctx.quadraticCurveTo(width * 0.66, height * 0.32, width * 0.84, height * 0.14);
      ctx.moveTo(width * 0.06, height * 0.46);
      ctx.lineTo(width * 0.86, height * 0.48);
      ctx.stroke();

      const metersPerLat = 111320;
      const metersPerLon = 111320 * Math.cos((pickup.lat * Math.PI) / 180);
      const pxPerMeter = 0.44;

      const toCanvas = (lat, lon) => {
        const dx = (lon - pickup.lon) * metersPerLon * pxPerMeter;
        const dy = -(lat - pickup.lat) * metersPerLat * pxPerMeter;
        return {
          x: Math.max(26, Math.min(width - 26, width * 0.5 + dx)),
          y: Math.max(46, Math.min(height - 38, height * 0.48 + dy)),
        };
      };

      // Subtle campus landmark dots
      CAMPUS_LANDMARKS.forEach((lm) => {
        const pt = toCanvas(lm.lat, lm.lon);
        ctx.fillStyle = 'rgba(15, 23, 42, 0.25)';
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, 3, 0, Math.PI * 2);
        ctx.fill();
      });

      const pPt = toCanvas(pickup.lat, pickup.lon);
      const rPt = toCanvas(animRoverRef.current.lat, animRoverRef.current.lon);

      // Animated GPS pulse ring
      const pulsePhase = ((now - startTs) % 2200) / 2200;
      const accRadius = Math.max(24, Math.min(68, accuracyMeters * 2.2));
      ctx.fillStyle = 'rgba(56, 189, 248, 0.16)';
      ctx.strokeStyle = 'rgba(0, 123, 255, 0.38)';
      ctx.lineWidth = 1.4;
      ctx.beginPath();
      ctx.arc(pPt.x, pPt.y, accRadius, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();

      ctx.strokeStyle = `rgba(0, 123, 255, ${(1 - pulsePhase) * 0.45})`;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.arc(pPt.x, pPt.y, 12 + pulsePhase * 34, 0, Math.PI * 2);
      ctx.stroke();

      // Volumetric blue path line
      ctx.save();
      ctx.strokeStyle = 'rgba(56, 189, 248, 0.34)';
      ctx.lineWidth = 12;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(rPt.x, rPt.y);
      ctx.lineTo(pPt.x, pPt.y);
      ctx.stroke();

      ctx.strokeStyle = '#0066ff';
      ctx.lineWidth = 4.5;
      ctx.setLineDash([10, 7]);
      ctx.lineDashOffset = -((now - startTs) * 0.025);
      ctx.beginPath();
      ctx.moveTo(rPt.x, rPt.y);
      ctx.lineTo(pPt.x, pPt.y);
      ctx.stroke();
      ctx.restore();

      // Pickup Pin
      ctx.fillStyle = '#0066ff';
      ctx.strokeStyle = '#ffffff';
      ctx.lineWidth = 3;
      ctx.beginPath();
      ctx.arc(pPt.x, pPt.y, 12.5, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      ctx.fillStyle = '#ffffff';
      ctx.beginPath();
      ctx.arc(pPt.x, pPt.y, 4.5, 0, Math.PI * 2);
      ctx.fill();

      // Directional Rover Beacon
      ctx.save();
      ctx.translate(rPt.x, rPt.y);
      ctx.rotate((headingDeg * Math.PI) / 180);
      const coneGrad = ctx.createRadialGradient(0, 0, 4, 0, -24, 28);
      coneGrad.addColorStop(0, 'rgba(56, 189, 248, 0.45)');
      coneGrad.addColorStop(1, 'rgba(56, 189, 248, 0)');
      ctx.fillStyle = coneGrad;
      ctx.beginPath();
      ctx.moveTo(0, 0);
      ctx.lineTo(-14, -28);
      ctx.lineTo(14, -28);
      ctx.closePath();
      ctx.fill();

      ctx.fillStyle = '#0b0f17';
      ctx.strokeStyle = '#ffffff';
      ctx.lineWidth = 3;
      ctx.beginPath();
      ctx.arc(0, 0, 14, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      ctx.fillStyle = '#38bdf8';
      ctx.beginPath();
      ctx.arc(0, -3, 4.5, 0, Math.PI * 2);
      ctx.fill();
      ctx.restore();

      rafId = requestAnimationFrame(drawFrame);
    };

    rafId = requestAnimationFrame(drawFrame);
    return () => cancelAnimationFrame(rafId);
  }, [useCanvasFallback, pickup.lat, pickup.lon, accuracyMeters, headingDeg]);

  const handleCanvasTap = (e) => {
    if (!canvasRef.current) return;
    const rect = canvasRef.current.getBoundingClientRect();
    const clickX = e.clientX - rect.left;
    const clickY = e.clientY - rect.top;
    const pxPerMeter = 0.44;
    const metersPerLat = 111320;
    const metersPerLon = 111320 * Math.cos((pickup.lat * Math.PI) / 180);

    const dxMeters = (clickX - rect.width * 0.5) / pxPerMeter;
    const dyMeters = -(clickY - rect.height * 0.48) / pxPerMeter;

    onPickupSelect(pickup.lat + dyMeters / metersPerLat, pickup.lon + dxMeters / metersPerLon);
  };

  return (
    <div className="campus-map-root">
      <div
        ref={mapContainerRef}
        className="leaflet-styled-surface"
        style={{
          width: '100%',
          height: '100%',
          display: useCanvasFallback ? 'none' : 'block',
        }}
        aria-label="Interactive Campus Map"
      />
      {useCanvasFallback && (
        <canvas
          ref={canvasRef}
          onClick={handleCanvasTap}
          style={{ width: '100%', height: '100%', display: 'block', cursor: 'crosshair' }}
          aria-label="Local Campus Coordinate Map Fallback"
        />
      )}
      <button
        type="button"
        className="map-mode-toggle"
        onClick={() => setUseCanvasFallback((prev) => !prev)}
        title={
          tilesLoadedCount > 0
            ? 'Switch between OpenStreetMap and Local Campus Canvas'
            : 'Toggle Local Campus Canvas / OSM Map'
        }
      >
        {useCanvasFallback ? <Compass size={12} /> : <Layers size={12} />}
        <span>{useCanvasFallback ? 'Campus Canvas' : 'OSM Map'}</span>
      </button>
    </div>
  );
}
