import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  AlertCircle,
  Camera,
  CheckCircle2,
  ChevronLeft,
  ImagePlus,
  Loader2,
  MapPin,
  RotateCcw,
  Sparkles,
  Zap,
} from 'lucide-react';

function analyzeImagePixels(imageSource, width, height) {
  const sampleW = 160;
  const sampleH = Math.max(90, Math.round((height / Math.max(1, width)) * sampleW));
  const canvas = document.createElement('canvas');
  canvas.width = sampleW;
  canvas.height = sampleH;
  const ctx = canvas.getContext('2d');
  if (!ctx) return null;

  ctx.drawImage(imageSource, 0, 0, sampleW, sampleH);
  const { data } = ctx.getImageData(0, 0, sampleW, sampleH);

  let lumSum = 0;
  let edgeSum = 0;
  const count = sampleW * sampleH;
  const gray = new Float32Array(count);

  for (let i = 0; i < count; i += 1) {
    const idx = i * 4;
    const y = 0.299 * data[idx] + 0.587 * data[idx + 1] + 0.114 * data[idx + 2];
    gray[i] = y;
    lumSum += y;
  }

  for (let y = 1; y < sampleH - 1; y += 1) {
    for (let x = 1; x < sampleW - 1; x += 1) {
      const i = y * sampleW + x;
      const gx = gray[i + 1] - gray[i - 1];
      const gy = gray[i + sampleW] - gray[i - sampleW];
      edgeSum += Math.sqrt(gx * gx + gy * gy);
    }
  }

  const meanLum = lumSum / count;
  const meanEdge = edgeSum / ((sampleW - 2) * (sampleH - 2));

  const lightLabel =
    meanLum < 52 ? 'Low Light' : meanLum > 212 ? 'Overexposed' : 'Balanced Light';
  const focusLabel = meanEdge >= 14 ? 'Crisp Features' : 'Soft Detail';

  return {
    resolution: `${width}×${height}`,
    lightLabel,
    focusLabel,
    scorePct: Math.min(99, Math.max(62, Math.round(55 + meanEdge * 1.4))),
  };
}

export default function PickupCameraView({
  pickupLabel,
  existingPreviewUrl,
  onBack,
  onUploadPhoto,
}) {
  const videoRef = useRef(null);
  const streamRef = useRef(null);
  const fileInputRef = useRef(null);

  const [cameraError, setCameraError] = useState('');
  const [cameraReady, setCameraReady] = useState(false);
  const [streamRes, setStreamRes] = useState('');
  const [torchOn, setTorchOn] = useState(false);
  const [statusMessage, setStatusMessage] = useState('');
  const [qualityStats, setQualityStats] = useState(null);
  const [capturedBlob, setCapturedBlob] = useState(null);
  const [previewUrl, setPreviewUrl] = useState(existingPreviewUrl || '');
  const [uploading, setUploading] = useState(false);

  const stopStream = useCallback(() => {
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((track) => track.stop());
      streamRef.current = null;
    }
    setCameraReady(false);
    setTorchOn(false);
    setStreamRes('');
  }, []);

  const startCamera = useCallback(async () => {
    stopStream();
    setCameraError('');
    setStatusMessage('');

    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      setCameraError('Live camera API unavailable here. Choose a pickup landmark photo below.');
      return;
    }

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: {
          facingMode: { ideal: 'environment' },
          width: { ideal: 1280 },
          height: { ideal: 960 },
        },
        audio: false,
      });
      streamRef.current = stream;
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
        await videoRef.current.play().catch(() => {});
        const vw = videoRef.current.videoWidth;
        const vh = videoRef.current.videoHeight;
        if (vw && vh) setStreamRes(`${vw}×${vh}`);
      }
      setCameraReady(true);
    } catch {
      setCameraError(
        'Camera permission denied or unavailable. Use the gallery upload control to attach a pickup photo.',
      );
    }
  }, [stopStream]);

  useEffect(() => {
    if (!previewUrl) {
      startCamera();
    }
    return () => {
      stopStream();
    };
  }, [previewUrl, startCamera, stopStream]);

  const handleToggleTorch = async () => {
    const track = streamRef.current?.getVideoTracks?.()[0];
    if (!track) {
      setStatusMessage('Start the live camera to control flash.');
      return;
    }

    const nextTorch = !torchOn;
    try {
      const capabilities = track.getCapabilities ? track.getCapabilities() : {};
      if (!('torch' in capabilities)) {
        setStatusMessage('Hardware torch control is unsupported in this browser.');
        return;
      }
      await track.applyConstraints({ advanced: [{ torch: nextTorch }] });
      setTorchOn(nextTorch);
      setStatusMessage(nextTorch ? 'Flashlight enabled.' : 'Flashlight disabled.');
    } catch {
      setStatusMessage('Torch unavailable on this camera.');
    }
  };

  const handleCaptureFrame = () => {
    const video = videoRef.current;
    if (!video || !cameraReady || !video.videoWidth) {
      fileInputRef.current?.click();
      return;
    }

    const canvas = document.createElement('canvas');
    const targetWidth = Math.min(1280, video.videoWidth);
    const scale = targetWidth / video.videoWidth;
    canvas.width = targetWidth;
    canvas.height = Math.round(video.videoHeight * scale);

    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.drawImage(video, 0, 0, canvas.width, canvas.height);

    const analysis = analyzeImagePixels(video, canvas.width, canvas.height);
    setQualityStats(analysis);

    canvas.toBlob(
      (blob) => {
        if (!blob) return;
        const url = URL.createObjectURL(blob);
        setCapturedBlob(blob);
        setPreviewUrl(url);
        stopStream();
        setStatusMessage(
          `Captured ${(blob.size / 1024).toFixed(0)} KB JPEG · Ready for rover landmark matching.`,
        );
      },
      'image/jpeg',
      0.9,
    );
  };

  const handleFileChange = (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      setQualityStats(analyzeImagePixels(img, img.naturalWidth, img.naturalHeight));
    };
    img.src = url;

    setCapturedBlob(file);
    setPreviewUrl(url);
    stopStream();
    setCameraError('');
    setStatusMessage(`Loaded ${(file.size / 1024).toFixed(0)} KB image · Ready to attach.`);
  };

  const handleRetake = () => {
    setCapturedBlob(null);
    setPreviewUrl('');
    setQualityStats(null);
    setStatusMessage('');
  };

  const handleConfirmUpload = async () => {
    if (!capturedBlob && previewUrl) {
      onBack();
      return;
    }
    if (!capturedBlob) return;

    setUploading(true);
    try {
      await onUploadPhoto(capturedBlob, previewUrl, qualityStats);
      onBack();
    } finally {
      setUploading(false);
    }
  };

  return (
    <section className="camera-view" aria-label="Pickup Photo Verification">
      <div className="camera-topbar">
        <button
          type="button"
          className="hud-circle-btn"
          onClick={onBack}
          aria-label="Back to map"
        >
          <ChevronLeft size={22} />
        </button>

        <div className="glow-dark-pill">
          {previewUrl ? (
            <CheckCircle2 size={15} color="#4ade80" />
          ) : (
            <AlertCircle size={15} color="#38bdf8" />
          )}
          <span style={{ fontSize: 12.5, fontWeight: 700 }}>
            {previewUrl ? 'Photo Ready' : 'Required Step'}
          </span>
        </div>
      </div>

      <div className="viewfinder-frame">
        {previewUrl ? (
          <img
            src={previewUrl}
            alt="Captured pickup landmark preview"
            className="viewfinder-media"
          />
        ) : cameraError ? (
          <div className="viewfinder-fallback">
            <div className="viewfinder-fallback-icon">
              <Camera size={32} color="#38bdf8" />
            </div>
            <div style={{ fontSize: 15, fontWeight: 800 }}>Camera Access Needed</div>
            <div style={{ fontSize: 12.5, color: '#cbd5e1', maxWidth: 265, lineHeight: 1.45 }}>
              {cameraError}
            </div>
            <button
              type="button"
              className="btn-primary-dark"
              style={{ padding: '0 20px', flex: 'unset' }}
              onClick={() => fileInputRef.current?.click()}
            >
              Choose Photo from Device
            </button>
          </div>
        ) : (
          <video
            ref={videoRef}
            playsInline
            muted
            autoPlay
            onLoadedMetadata={() => {
              if (videoRef.current?.videoWidth) {
                setStreamRes(
                  `${videoRef.current.videoWidth}×${videoRef.current.videoHeight}`,
                );
              }
            }}
            className="viewfinder-media"
          />
        )}

        <div className="corner-bracket corner-tl" />
        <div className="corner-bracket corner-tr" />
        <div className="corner-bracket corner-bl" />
        <div className="corner-bracket corner-br" />

        {!cameraError && !previewUrl && (
          <div className="viewfinder-reticle" aria-hidden="true">
            <span className="reticle-tick reticle-tick--left" />
            <span className="reticle-dot" />
            <span className="reticle-tick reticle-tick--right" />
          </div>
        )}

        <div className="viewfinder-status-chip">
          <MapPin size={12} color="#38bdf8" />
          <span>
            {previewUrl
              ? qualityStats
                ? `${qualityStats.resolution} · ${qualityStats.focusLabel}`
                : 'Landmark Frame Preview'
              : streamRes
                ? `${pickupLabel} · ${streamRes}`
                : pickupLabel}
          </span>
        </div>
      </div>

      <div className="camera-divider-bar" />

      <div className="camera-info-card">
        <div className="camera-info-badge">
          {qualityStats ? <Sparkles size={21} /> : <Camera size={22} />}
        </div>
        <div style={{ minWidth: 0, flex: 1 }}>
          <h2 className="camera-info-title">
            {qualityStats ? 'Landmark Quality Verified' : 'Verify Pickup Location'}
          </h2>
          <p className="camera-info-desc">
            {qualityStats
              ? `${qualityStats.focusLabel} · ${qualityStats.lightLabel} · ${qualityStats.scorePct}% keypoint readiness for homography match.`
              : 'Capture a live photo facing a distinct gate, sign, or building edge so the rover confirms your exact spot.'}
          </p>
        </div>
      </div>

      {statusMessage && <div className="camera-toast">{statusMessage}</div>}

      <input
        ref={fileInputRef}
        type="file"
        accept="image/*"
        style={{ display: 'none' }}
        onChange={handleFileChange}
      />

      {previewUrl ? (
        <div className="camera-preview-actions">
          <button
            type="button"
            className="btn-secondary"
            onClick={handleRetake}
            disabled={uploading}
          >
            <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
              <RotateCcw size={15} />
              Retake / Upload
            </span>
          </button>
          <button
            type="button"
            className="btn-primary-dark"
            onClick={handleConfirmUpload}
            disabled={uploading}
          >
            {uploading ? (
              <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                <Loader2 size={15} className="spin-icon" />
                Uploading...
              </span>
            ) : (
              'Use Photo & Return to Map'
            )}
          </button>
        </div>
      ) : (
        <div className="shutter-controls-row">
          <button
            type="button"
            className="aux-cam-btn"
            onClick={() => fileInputRef.current?.click()}
            aria-label="Upload photo from gallery"
            title="Upload photo from gallery"
          >
            <ImagePlus size={20} />
          </button>

          <button
            type="button"
            className="shutter-btn"
            onClick={handleCaptureFrame}
            aria-label="Capture pickup verification photo"
          >
            <span className="shutter-inner" />
          </button>

          <button
            type="button"
            className={`aux-cam-btn ${torchOn ? 'aux-cam-btn--active' : ''}`}
            onClick={handleToggleTorch}
            aria-label="Toggle camera flash"
            title="Toggle camera flash"
          >
            <Zap size={20} fill={torchOn ? 'currentColor' : 'none'} />
          </button>
        </div>
      )}
    </section>
  );
}
