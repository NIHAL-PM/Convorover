import React, { useRef, useState } from 'react';
import { CheckCircle2, ChevronRight, KeyRound, Loader2, X } from 'lucide-react';

export default function SlideToSummon({
  bookingActive,
  roverState,
  boardingPin,
  progressRatio,
  submitting,
  onSummon,
  onCancel,
  onCompleteRide,
}) {
  const trackRef = useRef(null);
  const dragStateRef = useRef({ active: false, startX: 0, maxTravel: 1, moved: false });
  const [offsetPx, setOffsetPx] = useState(0);
  const [isDragging, setIsDragging] = useState(false);

  const isArrived = roverState === 'Arrived' && !bookingActive;

  if (isArrived) {
    return (
      <div className="booked-action-row">
        <div
          className="booked-pill-status booked-pill-status--arrived"
          role="status"
          aria-live="polite"
        >
          <KeyRound size={16} />
          <span>Unlock Code #{boardingPin || '4829'}</span>
        </div>
        <button
          type="button"
          className="reset-trip-btn reset-trip-btn--primary"
          onClick={() => {
            setOffsetPx(0);
            onCompleteRide();
          }}
        >
          <CheckCircle2 size={15} />
          <span>Complete</span>
        </button>
      </div>
    );
  }

  if (bookingActive) {
    const pct = Math.max(8, Math.min(98, Math.round((progressRatio || 0) * 100)));
    return (
      <div className="booked-action-row">
        <div className="booked-pill-status" role="status" aria-live="polite">
          <div
            className="booked-progress-bar"
            style={{ width: `${pct}%` }}
            aria-hidden="true"
          />
          <Loader2 size={16} className="spin-icon" style={{ position: 'relative', zIndex: 1 }} />
          <span style={{ position: 'relative', zIndex: 1 }}>
            {roverState === 'Verifying Landmark'
              ? 'Matching Pickup Landmark...'
              : 'Rover En Route to You'}
          </span>
        </div>
        <button
          type="button"
          className="reset-trip-btn"
          onClick={() => {
            setOffsetPx(0);
            onCancel();
          }}
          aria-label="Cancel rover dispatch"
          title="Cancel dispatch"
        >
          <X size={16} />
          <span>Cancel</span>
        </button>
      </div>
    );
  }

  const getMaxTravel = () => {
    const trackWidth = trackRef.current?.clientWidth || 320;
    return Math.max(48, trackWidth - 58);
  };

  const triggerSummon = () => {
    const maxTravel = getMaxTravel();
    setOffsetPx(maxTravel);
    if (typeof navigator !== 'undefined' && navigator.vibrate) {
      navigator.vibrate(18);
    }
    setTimeout(() => {
      onSummon();
      setOffsetPx(0);
    }, 180);
  };

  const handlePointerDown = (e) => {
    if (submitting) return;
    e.currentTarget.setPointerCapture(e.pointerId);
    const maxTravel = getMaxTravel();
    dragStateRef.current = {
      active: true,
      startX: e.clientX - offsetPx,
      maxTravel,
      moved: false,
    };
    setIsDragging(true);
  };

  const handlePointerMove = (e) => {
    if (!dragStateRef.current.active) return;
    const raw = e.clientX - dragStateRef.current.startX;
    if (Math.abs(raw) > 5) {
      dragStateRef.current.moved = true;
    }
    const clamped = Math.max(0, Math.min(dragStateRef.current.maxTravel, raw));
    setOffsetPx(clamped);
  };

  const handlePointerUp = () => {
    if (!dragStateRef.current.active) return;
    const { maxTravel, moved } = dragStateRef.current;
    dragStateRef.current.active = false;
    setIsDragging(false);

    if (!moved || offsetPx >= maxTravel * 0.74) {
      triggerSummon();
    } else {
      setOffsetPx(0);
    }
  };

  const progress = Math.min(1, offsetPx / Math.max(1, getMaxTravel()));

  return (
    <div
      ref={trackRef}
      className="slider-track"
      role="group"
      aria-label="Slide to summon autonomous rover"
    >
      <div
        className="slider-progress-fill"
        style={{
          width: `${Math.max(14, Math.round(progress * 100))}%`,
          transition: isDragging ? 'none' : 'width 0.25s ease',
        }}
      />
      <span
        className="slider-label slider-shimmer"
        style={{ opacity: Math.max(0.18, 1 - progress * 1.15) }}
      >
        {submitting ? 'Dispatching Rover...' : 'Slide to Summon Rover'}
      </span>
      <button
        type="button"
        className="slider-thumb"
        style={{
          transform: `translateX(${offsetPx}px)`,
          transition: isDragging ? 'none' : 'transform 0.24s cubic-bezier(0.22, 1, 0.36, 1)',
        }}
        onPointerDown={handlePointerDown}
        onPointerMove={handlePointerMove}
        onPointerUp={handlePointerUp}
        onPointerCancel={handlePointerUp}
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            triggerSummon();
          }
        }}
        aria-label="Drag right or tap to summon rover"
      >
        <ChevronRight size={22} strokeWidth={2.7} />
      </button>
    </div>
  );
}
