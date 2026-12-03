(() => {
    'use strict';

    let audioCtx = null;

    function playBeep(ok = true) {
        try {
            const Ctx = window.AudioContext || window.webkitAudioContext;
            if (!Ctx) return;
            if (!audioCtx) audioCtx = new Ctx();
            if (audioCtx.state === 'suspended') {
                audioCtx.resume().catch(() => {});
            }
            const osc = audioCtx.createOscillator();
            const gain = audioCtx.createGain();
            osc.type = ok ? 'sine' : 'triangle';
            osc.frequency.setValueAtTime(ok ? 1046.5 : 320, audioCtx.currentTime);
            if (ok) {
                osc.frequency.exponentialRampToValueAtTime(1480, audioCtx.currentTime + 0.09);
            }
            gain.gain.setValueAtTime(0.08, audioCtx.currentTime);
            gain.gain.exponentialRampToValueAtTime(0.001, audioCtx.currentTime + 0.14);
            osc.connect(gain);
            gain.connect(audioCtx.destination);
            osc.start();
            osc.stop(audioCtx.currentTime + 0.15);
        } catch {
            // Audio blocked or unsupported
        }
    }

    // --- Pure-JS EAN-13 & EAN-8 horizontal scanline decoder (CSP-safe fallback) ---
    const L_PATTERNS = {
        '0001101': 0, '0011001': 1, '0010011': 2, '0111101': 3, '0100011': 4,
        '0110001': 5, '0101111': 6, '0111011': 7, '0110111': 8, '0001011': 9,
    };
    const G_PATTERNS = {
        '0100111': 0, '0110011': 1, '0011011': 2, '0100001': 3, '0011101': 4,
        '0111001': 5, '0000101': 6, '0010001': 7, '0001001': 8, '0010111': 9,
    };
    const R_PATTERNS = {
        '1110010': 0, '1100110': 1, '1101100': 2, '1000010': 3, '1011100': 4,
        '1001110': 5, '1010000': 6, '1000100': 7, '1001000': 8, '1110100': 9,
    };
    const FIRST_DIGIT_BY_PARITY = {
        'LLLLLL': 0, 'LLGLGG': 1, 'LLGGLG': 2, 'LLGGGL': 3, 'LGLLGG': 4,
        'LGGLLG': 5, 'LGGGLL': 6, 'LGLGLG': 7, 'LGLGGL': 8, 'LGGLGL': 9,
    };

    function verifyEanCheckDigit(digitsStr) {
        if (!/^\d+$/.test(digitsStr)) return false;
        const len = digitsStr.length;
        if (len !== 13 && len !== 8) return false;
        let sum = 0;
        for (let i = 0; i < len - 1; i++) {
            const d = digitsStr.charCodeAt(i) - 48;
            const weight = (len === 13)
                ? (i % 2 === 0 ? 1 : 3)
                : (i % 2 === 0 ? 3 : 1);
            sum += d * weight;
        }
        const check = (10 - (sum % 10)) % 10;
        return check === (digitsStr.charCodeAt(len - 1) - 48);
    }

    function readModuleBits(rowLum, startPx, moduleCount, moduleWidth) {
        const w = rowLum.length;
        let minL = 255;
        let maxL = 0;
        const endPx = Math.min(w - 1, Math.ceil(startPx + moduleCount * moduleWidth));
        const begin = Math.max(0, Math.floor(startPx));
        for (let x = begin; x <= endPx; x++) {
            const v = rowLum[x];
            if (v < minL) minL = v;
            if (v > maxL) maxL = v;
        }
        if (maxL - minL < 28) return null;
        const thr = (minL + maxL) * 0.5;
        let bits = '';
        for (let m = 0; m < moduleCount; m++) {
            const center = startPx + (m + 0.5) * moduleWidth;
            const x = Math.round(center);
            if (x < 0 || x >= w) return null;
            bits += rowLum[x] < thr ? '1' : '0';
        }
        return bits;
    }

    function tryDecodeEanRow(rowLum) {
        const w = rowLum.length;
        let minL = 255;
        let maxL = 0;
        for (let i = 0; i < w; i++) {
            const v = rowLum[i];
            if (v < minL) minL = v;
            if (v > maxL) maxL = v;
        }
        if (maxL - minL < 34) return null;
        const thr = (minL + maxL) * 0.48;

        // Run-length encode luminance row
        const runs = [];
        let curBit = rowLum[0] < thr ? 1 : 0;
        let curLen = 1;
        let curStart = 0;
        for (let i = 1; i < w; i++) {
            const b = rowLum[i] < thr ? 1 : 0;
            if (b === curBit) {
                curLen++;
            } else {
                runs.push({ bit: curBit, len: curLen, start: curStart });
                curBit = b;
                curLen = 1;
                curStart = i;
            }
        }
        runs.push({ bit: curBit, len: curLen, start: curStart });
        if (runs.length < 36) return null;

        // Scan for quiet zone (white) followed by 101 start guard
        for (let i = 1; i < runs.length - 20; i++) {
            const q = runs[i - 1];
            const b1 = runs[i];
            const w1 = runs[i + 1];
            const b2 = runs[i + 2];
            if (q.bit !== 0 || b1.bit !== 1 || w1.bit !== 0 || b2.bit !== 1) continue;
            const modW = (b1.len + w1.len + b2.len) / 3;
            if (modW < 1.3 || modW > 14) continue;
            if (Math.abs(b1.len - modW) > modW * 0.7 || Math.abs(w1.len - modW) > modW * 0.7 || Math.abs(b2.len - modW) > modW * 0.7) {
                continue;
            }
            if (q.len < modW * 4) continue;

            // Try EAN-13 (95 modules)
            const startPx = b1.start;
            if (startPx + 95 * modW <= w) {
                const bits13 = readModuleBits(rowLum, startPx, 95, modW);
                if (bits13 && bits13.startsWith('101') && bits13.slice(45, 50) === '01010' && bits13.slice(92, 95) === '101') {
                    let parity = '';
                    const leftDigits = [];
                    let valid = true;
                    for (let d = 0; d < 6; d++) {
                        const seg = bits13.slice(3 + d * 7, 10 + d * 7);
                        if (L_PATTERNS[seg] !== undefined) {
                            parity += 'L';
                            leftDigits.push(L_PATTERNS[seg]);
                        } else if (G_PATTERNS[seg] !== undefined) {
                            parity += 'G';
                            leftDigits.push(G_PATTERNS[seg]);
                        } else {
                            valid = false;
                            break;
                        }
                    }
                    const first = valid ? FIRST_DIGIT_BY_PARITY[parity] : undefined;
                    if (valid && first !== undefined) {
                        const rightDigits = [];
                        for (let d = 0; d < 6; d++) {
                            const seg = bits13.slice(50 + d * 7, 57 + d * 7);
                            if (R_PATTERNS[seg] !== undefined) {
                                rightDigits.push(R_PATTERNS[seg]);
                            } else {
                                valid = false;
                                break;
                            }
                        }
                        if (valid) {
                            const code13 = String(first) + leftDigits.join('') + rightDigits.join('');
                            if (verifyEanCheckDigit(code13)) return code13;
                        }
                    }
                }
            }

            // Try EAN-8 (67 modules)
            if (startPx + 67 * modW <= w) {
                const bits8 = readModuleBits(rowLum, startPx, 67, modW);
                if (bits8 && bits8.startsWith('101') && bits8.slice(31, 36) === '01010' && bits8.slice(64, 67) === '101') {
                    let valid = true;
                    const digits = [];
                    for (let d = 0; d < 4; d++) {
                        const seg = bits8.slice(3 + d * 7, 10 + d * 7);
                        if (L_PATTERNS[seg] !== undefined) {
                            digits.push(L_PATTERNS[seg]);
                        } else {
                            valid = false;
                            break;
                        }
                    }
                    if (valid) {
                        for (let d = 0; d < 4; d++) {
                            const seg = bits8.slice(36 + d * 7, 43 + d * 7);
                            if (R_PATTERNS[seg] !== undefined) {
                                digits.push(R_PATTERNS[seg]);
                            } else {
                                valid = false;
                                break;
                            }
                        }
                    }
                    if (valid) {
                        const code8 = digits.join('');
                        if (verifyEanCheckDigit(code8)) return code8;
                    }
                }
            }
        }
        return null;
    }

    function decodeEanFromCanvas(ctx, width, height) {
        const bandTop = Math.floor(height * 0.30);
        const bandBottom = Math.floor(height * 0.70);
        const step = Math.max(4, Math.floor((bandBottom - bandTop) / 14));
        const rowLum = new Uint8Array(width);
        for (let y = bandTop; y <= bandBottom; y += step) {
            const img = ctx.getImageData(0, y, width, 1).data;
            for (let x = 0; x < width; x++) {
                const off = x * 4;
                rowLum[x] = (img[off] * 77 + img[off + 1] * 150 + img[off + 2] * 29) >> 8;
            }
            const decoded = tryDecodeEanRow(rowLum);
            if (decoded) return decoded;
        }
        return null;
    }

    let zxingLoadPromise = null;
    let zxingReader = null;

    function absAssetUrl(rel) {
        try {
            return new URL(rel, window.location.href).href;
        } catch {
            return rel;
        }
    }

    function ensureZxingLoaded() {
        if (window.ZXing && window.ZXing.MultiFormatReader) {
            return Promise.resolve(window.ZXing);
        }
        if (zxingLoadPromise) return zxingLoadPromise;
        zxingLoadPromise = new Promise((resolve, reject) => {
            const script = document.createElement('script');
            script.src = absAssetUrl('assets/vendor/zxing/zxing.min.js');
            script.async = true;
            script.onload = () => {
                if (window.ZXing && window.ZXing.MultiFormatReader) {
                    resolve(window.ZXing);
                } else {
                    reject(new Error('ZXing knjižnica se ni pravilno naložila.'));
                }
            };
            script.onerror = () => {
                zxingLoadPromise = null;
                reject(new Error('Napaka pri nalaganju lokalnega ZXing dekoderja.'));
            };
            document.head.appendChild(script);
        });
        return zxingLoadPromise;
    }

    function getZxingReader() {
        if (!window.ZXing || !window.ZXing.MultiFormatReader) return null;
        if (!zxingReader) {
            const Z = window.ZXing;
            const hints = new Map();
            const fmts = ['EAN_13', 'EAN_8', 'UPC_A', 'UPC_E', 'CODE_128', 'CODE_39', 'ITF', 'QR_CODE']
                .map((k) => Z.BarcodeFormat && Z.BarcodeFormat[k])
                .filter((v) => v !== undefined);
            if (Z.DecodeHintType && Z.DecodeHintType.POSSIBLE_FORMATS && fmts.length > 0) {
                hints.set(Z.DecodeHintType.POSSIBLE_FORMATS, fmts);
            }
            if (Z.DecodeHintType && Z.DecodeHintType.TRY_HARDER) {
                hints.set(Z.DecodeHintType.TRY_HARDER, true);
            }
            zxingReader = new Z.MultiFormatReader();
            zxingReader.setHints(hints);
        }
        return zxingReader;
    }

    function decodeWithZxingCanvas(canvas) {
        const reader = getZxingReader();
        if (!reader || !window.ZXing) return null;
        try {
            const Z = window.ZXing;
            const source = new Z.HTMLCanvasElementLuminanceSource(canvas);
            const bitmap = new Z.BinaryBitmap(new Z.HybridBinarizer(source));
            const res = reader.decode(bitmap);
            return res ? String(res.getText() || '').trim() || null : null;
        } catch {
            return null;
        }
    }

    function open(options = {}) {
        const host = document.getElementById('modalHost');
        if (!host) return;

        const title = options.title || 'Optični čitalnik črtnih kod';
        let continuous = !!options.continuous;
        const onDetected = typeof options.onDetected === 'function' ? options.onDetected : () => {};
        const onSwitchToReceipt = typeof options.onSwitchToReceipt === 'function' ? options.onSwitchToReceipt : null;

        let stream = null;
        let closed = false;
        let rafId = null;
        let torchOn = false;
        let lastSentCode = '';
        let lastSentAt = 0;
        let candidateCode = '';
        let candidateHits = 0;
        let detector = null;
        let usingNative = false;
        let zxingReady = !!(window.ZXing && window.ZXing.MultiFormatReader);

        if ('BarcodeDetector' in window) {
            try {
                detector = new window.BarcodeDetector({
                    formats: ['ean_13', 'ean_8', 'upc_a', 'upc_e', 'code_128', 'code_39', 'itf', 'qr_code'],
                });
                usingNative = true;
            } catch {
                detector = null;
            }
        }

        const modeTabsHtml = onSwitchToReceipt ? `
            <div class="scanner-mode-tabs">
                <button type="button" class="chip active" id="bcModeBarcode">📊 Črtna koda</button>
                <button type="button" class="chip" id="bcModeReceipt">🧾 Račun</button>
            </div>
        ` : '';

        const backdrop = document.createElement('div');
        backdrop.className = 'modal-backdrop';
        backdrop.innerHTML = `
            <div class="modal-dialog modal-scanner" role="dialog" aria-modal="true" aria-label="${title.replace(/"/g, '&quot;')}">
                <div class="modal-head">
                    <div>
                        <div class="row-gap" style="gap:8px;align-items:center;">
                            <h3 class="card-title" style="margin:0">${title}</h3>
                            <span class="pill ok" style="font-size:11px;padding:2px 8px;">🔒 V brskalniku</span>
                        </div>
                        <p class="muted" id="scanEngineHint" style="margin:2px 0 0">Inicializacija kamere...</p>
                    </div>
                    <button type="button" class="btn btn-sm" id="scanCloseBtn" aria-label="Zapri">✕</button>
                </div>
                <div class="modal-body">
                    ${modeTabsHtml}
                    <div class="scanner-viewport">
                        <video id="scanVideo" autoplay playsinline muted></video>
                        <div class="scanner-frame">
                            <div class="scanner-laser"></div>
                        </div>
                        <div class="scanner-status-badge" id="scanFeedbackBadge">Usmeri kodo v rdeč žarek</div>
                    </div>
                    <div class="row-gap" style="justify-content:space-between;margin-top:10px">
                        <label class="row-gap muted" style="cursor:pointer">
                            <input type="checkbox" id="scanContinuousChk" ${continuous ? 'checked' : ''} style="width:auto">
                            Neprekinjeno skeniranje
                        </label>
                        <div class="row-gap">
                            <button type="button" class="btn btn-sm" id="scanPhotoBtn">🖼️ Slika</button>
                            <input type="file" id="scanPhotoInput" accept="image/*" capture="environment" hidden>
                            <button type="button" class="btn btn-sm" id="scanTorchBtn" hidden>🔦 Lučka</button>
                        </div>
                    </div>
                    <form id="scanManualForm" class="row-gap" style="margin-top:12px">
                        <input type="text" id="scanManualInput" placeholder="Ali ročno vpiši / poskeniraj z USB čitalcem..." style="flex:1;min-width:190px">
                        <button type="submit" class="btn btn-primary btn-sm">Potrdi kodo</button>
                    </form>
                </div>
            </div>
        `;
        host.appendChild(backdrop);

        const video = backdrop.querySelector('#scanVideo');
        const hintEl = backdrop.querySelector('#scanEngineHint');
        const badgeEl = backdrop.querySelector('#scanFeedbackBadge');
        const torchBtn = backdrop.querySelector('#scanTorchBtn');
        const photoBtn = backdrop.querySelector('#scanPhotoBtn');
        const photoInp = backdrop.querySelector('#scanPhotoInput');
        const contChk = backdrop.querySelector('#scanContinuousChk');
        const manualForm = backdrop.querySelector('#scanManualForm');
        const manualInput = backdrop.querySelector('#scanManualInput');
        const closeBtn = backdrop.querySelector('#scanCloseBtn');
        const switchReceiptBtn = backdrop.querySelector('#bcModeReceipt');

        const canvas = document.createElement('canvas');
        const ctx = canvas.getContext('2d', { willReadFrequently: true });

        function cleanup() {
            if (closed) return;
            closed = true;
            if (rafId) cancelAnimationFrame(rafId);
            if (stream) {
                stream.getTracks().forEach((t) => t.stop());
                stream = null;
            }
            document.removeEventListener('keydown', onKey);
            backdrop.remove();
        }

        function onKey(e) {
            if (e.key === 'Escape') cleanup();
        }
        document.addEventListener('keydown', onKey);

        backdrop.addEventListener('click', (e) => {
            if (e.target === backdrop) cleanup();
        });
        closeBtn.addEventListener('click', cleanup);
        contChk.addEventListener('change', () => {
            continuous = contChk.checked;
        });

        if (switchReceiptBtn && onSwitchToReceipt) {
            switchReceiptBtn.addEventListener('click', () => {
                cleanup();
                onSwitchToReceipt();
            });
        }

        function emitDetected(rawCode, skipConsensus = false) {
            const code = String(rawCode || '').trim();
            if (!code) return;
            const now = Date.now();
            if (!skipConsensus) {
                if (code === candidateCode) {
                    candidateHits++;
                } else {
                    candidateCode = code;
                    candidateHits = 1;
                }
                if (candidateHits < 2) return;
            }
            if (code === lastSentCode && now - lastSentAt < 1600) return;

            lastSentCode = code;
            lastSentAt = now;
            candidateCode = '';
            candidateHits = 0;

            playBeep(true);
            badgeEl.textContent = `Zaznano: ${code}`;
            badgeEl.classList.add('ok');
            onDetected(code);

            if (!continuous) {
                setTimeout(cleanup, 180);
            }
        }

        manualForm.addEventListener('submit', (e) => {
            e.preventDefault();
            const val = manualInput.value.trim();
            if (!val) return;
            manualInput.value = '';
            emitDetected(val, true);
        });

        photoBtn.addEventListener('click', () => photoInp.click());
        photoInp.addEventListener('change', async () => {
            const file = photoInp.files && photoInp.files[0];
            photoInp.value = '';
            if (!file) return;
            badgeEl.textContent = 'Dekodiranje slike...';
            try {
                const imgUrl = URL.createObjectURL(file);
                const img = new Image();
                await new Promise((res, rej) => {
                    img.onload = res;
                    img.onerror = rej;
                    img.src = imgUrl;
                });
                URL.revokeObjectURL(imgUrl);

                const scale = Math.min(1, 1400 / Math.max(img.width, img.height, 1));
                const pw = Math.max(1, Math.round(img.width * scale));
                const ph = Math.max(1, Math.round(img.height * scale));
                canvas.width = pw;
                canvas.height = ph;
                ctx.drawImage(img, 0, 0, pw, ph);

                if (detector) {
                    try {
                        const found = await detector.detect(canvas);
                        if (found && found.length > 0 && found[0].rawValue) {
                            emitDetected(found[0].rawValue, true);
                            return;
                        }
                    } catch { /* fall through */ }
                }
                await ensureZxingLoaded();
                zxingReady = true;
                const zCode = decodeWithZxingCanvas(canvas) || decodeEanFromCanvas(ctx, pw, ph);
                if (zCode) {
                    emitDetected(zCode, true);
                } else {
                    playBeep(false);
                    badgeEl.textContent = 'Na sliki ni bilo zaznane črtne kode.';
                }
            } catch {
                playBeep(false);
                badgeEl.textContent = 'Napaka pri branju slike.';
            }
        });

        let lastLoopMs = 0;
        let busyNative = false;

        async function tick(nowMs) {
            if (closed) return;
            rafId = requestAnimationFrame(tick);
            if (nowMs - lastLoopMs < 140) return;
            if (!video || video.readyState < 2 || !video.videoWidth) return;
            lastLoopMs = nowMs;

            if (detector && !busyNative) {
                busyNative = true;
                try {
                    const barcodes = await detector.detect(video);
                    if (barcodes && barcodes.length > 0 && barcodes[0].rawValue) {
                        emitDetected(barcodes[0].rawValue, true);
                        busyNative = false;
                        return;
                    }
                } catch {
                    // Fall back to ZXing / canvas scanline
                }
                busyNative = false;
            }

            if (ctx) {
                const w = Math.min(800, video.videoWidth);
                const h = Math.round((video.videoHeight / video.videoWidth) * w);
                if (canvas.width !== w || canvas.height !== h) {
                    canvas.width = w;
                    canvas.height = h;
                }
                ctx.drawImage(video, 0, 0, w, h);

                if (zxingReady) {
                    const zCode = decodeWithZxingCanvas(canvas);
                    if (zCode) {
                        emitDetected(zCode, true);
                        return;
                    }
                }

                const eanCode = decodeEanFromCanvas(ctx, w, h);
                if (eanCode) {
                    emitDetected(eanCode, false);
                }
            }
        }

        async function startCamera() {
            if (!usingNative) {
                ensureZxingLoaded()
                    .then(() => {
                        zxingReady = true;
                        if (!closed && stream) {
                            hintEl.textContent = 'Aktivno: lokalni ZXing (EAN/Code128/QR) v brskalniku';
                        }
                    })
                    .catch(() => {
                        if (!closed) {
                            hintEl.textContent = 'Aktivno: lokalni EAN-13 / EAN-8 optični dekoder';
                        }
                    });
            }

            if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
                hintEl.textContent = 'Kamera v živo ni na voljo – uporabi 🖼️ Slika ali ročni vnos.';
                badgeEl.textContent = 'Kamera ni podprta v tem brskalniku';
                manualInput.focus();
                return;
            }
            try {
                stream = await navigator.mediaDevices.getUserMedia({
                    video: {
                        facingMode: { ideal: 'environment' },
                        width: { ideal: 1280 },
                        height: { ideal: 720 },
                    },
                    audio: false,
                });
                video.srcObject = stream;
                await video.play();
                hintEl.textContent = usingNative
                    ? 'Aktivno: strojni BarcodeDetector (EAN / Code128 / QR)'
                    : (zxingReady
                        ? 'Aktivno: lokalni ZXing (EAN / Code128 / QR) v brskalniku'
                        : 'Nalagam lokalni ZXing dekoder + EAN rezervo...');

                const track = stream.getVideoTracks()[0];
                if (track && typeof track.getCapabilities === 'function') {
                    const caps = track.getCapabilities();
                    if (caps && caps.torch) {
                        torchBtn.hidden = false;
                        torchBtn.addEventListener('click', async () => {
                            torchOn = !torchOn;
                            try {
                                await track.applyConstraints({ advanced: [{ torch: torchOn }] });
                                torchBtn.classList.toggle('btn-primary', torchOn);
                            } catch {
                                torchOn = false;
                            }
                        });
                    }
                }

                rafId = requestAnimationFrame(tick);
            } catch (err) {
                hintEl.textContent = 'Dostop do kamere zavrnjen – uporabi 🖼️ Slika ali ročni vnos.';
                badgeEl.textContent = (err && err.message) ? err.message : 'Kamera ni dostopna';
                manualInput.focus();
            }
        }

        startCamera();
    }

    window.SkladisceBarcodeScanner = {
        open,
        playBeep,
    };
})();
