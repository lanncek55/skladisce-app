(() => {
    'use strict';

    const RECEIPT_KEYWORDS = /\b(?:ra[cč]un(?:a|om|u)?|st\.?\s*ra[cč]|št\.?\s*ra[cč]|blagajn[aei]?|skupaj|ddv|tovarni[sš]ka|bre[zž]ice|celov[sš]ka|prevzem|eft|trgovina\s*d\.?o\.?o|jysk|znesek)\b/i;
    const RECEIPT_NO_RE = /(?:(?:št\.?|st\.?)\s*ra[cč](?:un[aeiuo]?)?(?:\/storno)?|ra[cč]un\s*(?:št\.?|st\.?))[\s.:#-]+([0-9a-zA-Z\-\/]{2,})/i;

    function escHtml(v) {
        return String(v ?? '')
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }
    const RECEIPT_DATE_RE = /datum[\s.:]*([0-9./]+(?:\s+[0-9:]+)?)/i;
    const BARCODE_LONG_RE = /\b([0-9]{16,24})\b/;
    const ART_LINE_RE = /(?:artikel|art\.?|šifra|sifra|koda)?[\s.:]*\b([0-9OTILSB]{7,8})\b/i;
    const HAS_ART_WORD_RE = /(?:artikel|art\.?|šifra|sifra|koda)/i;
    const PRICE_RE = /([0-9]+[.,][0-9]{2})\s*(?:€|e|eur)?/i;
    const QTY_INLINE_RE = /\b([0-9]+)\s*(?:x|kom|kos|pcs)\b/i;
    const QTY_PRICE_PREV_RE = /^([0-9]+)\s*[xX*]\s*([0-9]+[.,][0-9]{2})/;
    const SKIP_HEADER_RE = /^(?:skupaj|ddv|neto|popust|znesek|cena|vrnjen|plačano|placano|eft)\b/i;
    const META_LINE_RE = /(?:št\.?\s*ra[cč]|st\.?\s*ra[cč]|datum|davčna|davcna|zoi|eor|blagajn)/i;

    function sanitizeDigits(s) {
        return String(s || '')
            .trim()
            .toUpperCase()
            .replace(/O/g, '0')
            .replace(/I/g, '1')
            .replace(/L/g, '1')
            .replace(/T/g, '7')
            .replace(/S/g, '5')
            .replace(/B/g, '8');
    }

    function escapeRegex(s) {
        return String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    }

    /**
     * Port of WarehouseOcrParser.parseReceipt + catalog barcode/SKU fallback for noisy OCR.
     */
    function parseReceiptText(rawText, knownItems = []) {
        if (!rawText || !String(rawText).trim()) return null;
        const text = String(rawText);
        const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);

        const hasKeyword = RECEIPT_KEYWORDS.test(text);
        const receiptNo = (text.match(RECEIPT_NO_RE) || [])[1] || '';
        const receiptDate = (text.match(RECEIPT_DATE_RE) || [])[1] || '';
        const barcode = (text.match(BARCODE_LONG_RE) || [])[1] || '';

        const itemsMap = new Map();

        function addOrMergeItem(sku, name, qty, price) {
            const cleanSku = String(sku || '').trim();
            if (!cleanSku) return;
            const prev = itemsMap.get(cleanSku);
            if (prev) {
                prev.qty += qty;
                if (!prev.price && price) prev.price = price;
                if ((!prev.name || prev.name.startsWith('Artikel ')) && name && !name.startsWith('Artikel ')) {
                    prev.name = name;
                }
            } else {
                itemsMap.set(cleanSku, {
                    sku: cleanSku,
                    name: name || `Artikel ${cleanSku}`,
                    qty: Math.max(1, qty || 1),
                    price: price || '',
                });
            }
        }

        function lookBackNameAndQty(idx) {
            let qty = null;
            let unitPrice = '';
            let name = '';
            for (let back = 1; back <= 3; back++) {
                const j = idx - back;
                if (j < 0) break;
                const cand = lines[j];
                const qp = cand.match(QTY_PRICE_PREV_RE);
                if (qp) {
                    qty = parseInt(qp[1], 10) || 1;
                    unitPrice = qp[2].replace(',', '.');
                    continue;
                }
                if (/(?:artikel|art\.?|šifra|sifra|koda)\s*[0-9]{7,8}/i.test(cand)) break;
                if (SKIP_HEADER_RE.test(cand)) break;
                if (RECEIPT_KEYWORDS.test(cand) && cand.length < 35) continue;
                if (cand.length > 2 && !/^[0-9.,\s€eE\-*\/]+$/.test(cand)) {
                    name = cand.replace(/\?(\d+)/g, 'Ø$1').replace(/^\?\s*/, 'Ø');
                    break;
                }
            }
            return { qty, unitPrice, name };
        }

        for (let i = 0; i < lines.length; i++) {
            const line = lines[i];
            const artMatch = line.match(ART_LINE_RE);
            const hasArtWord = HAS_ART_WORD_RE.test(line);
            const priceMatch = line.match(PRICE_RE);
            if (!artMatch) continue;

            const rawDigits = sanitizeDigits(artMatch[1]);
            if (!/^[0-9]{7,8}$/.test(rawDigits)) continue;

            if (hasArtWord || (priceMatch && hasKeyword)) {
                const inlineQtyMatch = line.match(QTY_INLINE_RE);
                let qty = inlineQtyMatch ? (parseInt(inlineQtyMatch[1], 10) || 1) : 1;
                const totalPrice = priceMatch ? priceMatch[1] : '';
                const lb = lookBackNameAndQty(i);
                if (lb.qty !== null) qty = lb.qty;

                let name = lb.name;
                if (!name) {
                    const cleaned = line
                        .replace(/(?:artikel|art\.?|šifra|sifra|koda)/gi, '')
                        .replace(artMatch[1], '')
                        .replace(/[0-9]+[.,][0-9]{2}\s*(?:€|e|eur)?/gi, '')
                        .trim();
                    if (cleaned.length > 3) name = cleaned;
                }
                addOrMergeItem(rawDigits, name || `Artikel ${rawDigits}`, qty, lb.unitPrice || totalPrice);
            }
        }

        // Catalog lookup fallback for noisy OCR lines that match known SKUs or paired barcodes
        if (Array.isArray(knownItems) && knownItems.length > 0) {
            const codeLookup = [];
            for (const it of knownItems) {
                if (it && it.sku) {
                    codeLookup.push({ code: String(it.sku), item: it });
                }
                for (const b of (it && it.barcodes) || []) {
                    if (b && b.barcode) {
                        codeLookup.push({ code: String(b.barcode), item: it });
                    }
                }
            }

            for (let i = 0; i < lines.length; i++) {
                const line = lines[i];
                if (META_LINE_RE.test(line)) continue;
                const sanitizedLine = line.replace(/\b[0-9OTILSB]{7,14}\b/gi, (m) => sanitizeDigits(m));

                for (const entry of codeLookup) {
                    const re = new RegExp(`(?:^|[^0-9])${escapeRegex(entry.code)}(?:$|[^0-9])`);
                    if (re.test(sanitizedLine)) {
                        if (itemsMap.has(entry.item.sku)) break;
                        const inlineQ = line.match(QTY_INLINE_RE);
                        const lb = lookBackNameAndQty(i);
                        const qty = lb.qty !== null ? lb.qty : (inlineQ ? (parseInt(inlineQ[1], 10) || 1) : 1);
                        const priceM = line.match(PRICE_RE);
                        addOrMergeItem(entry.item.sku, entry.item.name, qty, lb.unitPrice || (priceM ? priceM[1] : ''));
                        break;
                    }
                }
            }
        }

        const items = Array.from(itemsMap.values());
        if (items.length === 0) return null;

        const isReceipt = (hasKeyword && items.length > 0) || items.length >= 2 || (Array.isArray(knownItems) && knownItems.length > 0 && items.some((x) => knownItems.some((k) => k.sku === x.sku)));
        if (!isReceipt) return null;

        return {
            receiptNo: receiptNo || (barcode ? barcode.slice(0, 10) : `RAČUN-${Date.now() % 10000}`),
            receiptDate,
            barcode,
            items,
            rawText: text,
        };
    }

    // Browser UI + Client-Side Tesseract v5 Worker
    if (typeof window === 'undefined' || typeof document === 'undefined') {
        if (typeof module !== 'undefined' && module.exports) {
            module.exports = { parseReceiptText };
        }
        return;
    }

    let tesseractLoadPromise = null;
    let cachedWorker = null;
    let progressHandler = null;

    function absAssetUrl(rel) {
        try {
            return new URL(rel, window.location.href).href;
        } catch {
            return rel;
        }
    }

    function ensureTesseractLoaded() {
        if (window.Tesseract && typeof window.Tesseract.createWorker === 'function') {
            return Promise.resolve(window.Tesseract);
        }
        if (tesseractLoadPromise) return tesseractLoadPromise;
        tesseractLoadPromise = new Promise((resolve, reject) => {
            const script = document.createElement('script');
            script.src = absAssetUrl('assets/vendor/tesseract/tesseract.min.js');
            script.async = true;
            script.onload = () => {
                if (window.Tesseract && typeof window.Tesseract.createWorker === 'function') {
                    resolve(window.Tesseract);
                } else {
                    reject(new Error('Tesseract.js se ni pravilno naložil.'));
                }
            };
            script.onerror = () => {
                tesseractLoadPromise = null;
                reject(new Error('Napaka pri nalaganju lokalnega OCR pogona.'));
            };
            document.head.appendChild(script);
        });
        return tesseractLoadPromise;
    }

    async function getOcrWorker(onProgress) {
        progressHandler = onProgress;
        const T = await ensureTesseractLoaded();
        if (!cachedWorker) {
            cachedWorker = await T.createWorker('slv', 1, {
                workerPath: absAssetUrl('assets/vendor/tesseract/worker.min.js'),
                corePath: absAssetUrl('assets/vendor/tesseract'),
                langPath: absAssetUrl('assets/vendor/tesseract/lang'),
                workerBlobURL: false,
                logger: (m) => {
                    if (typeof progressHandler === 'function' && m) {
                        progressHandler(m);
                    }
                },
            });
        }
        return cachedWorker;
    }

    function preprocessImageToCanvas(sourceImgOrVideo, srcW, srcH) {
        const maxW = 1600;
        const scale = Math.min(1, maxW / Math.max(srcW, 1));
        const w = Math.max(1, Math.round(srcW * scale));
        const h = Math.max(1, Math.round(srcH * scale));
        const canvas = document.createElement('canvas');
        canvas.width = w;
        canvas.height = h;
        const ctx = canvas.getContext('2d', { willReadFrequently: true });
        ctx.drawImage(sourceImgOrVideo, 0, 0, w, h);

        // Grayscale + gentle contrast boost for thermal paper text
        const imgData = ctx.getImageData(0, 0, w, h);
        const d = imgData.data;
        let minL = 255;
        let maxL = 0;
        for (let i = 0; i < d.length; i += 4) {
            const lum = (d[i] * 77 + d[i + 1] * 150 + d[i + 2] * 29) >> 8;
            if (lum < minL) minL = lum;
            if (lum > maxL) maxL = lum;
            d[i] = d[i + 1] = d[i + 2] = lum;
        }
        const span = Math.max(40, maxL - minL);
        for (let i = 0; i < d.length; i += 4) {
            const stretched = Math.min(255, Math.max(0, Math.round(((d[i] - minL) * 255) / span)));
            d[i] = d[i + 1] = d[i + 2] = stretched;
        }
        ctx.putImageData(imgData, 0, 0);
        return canvas;
    }

    function translateTesseractStatus(status) {
        const s = String(status || '').toLowerCase();
        if (s.includes('loading tesseract')) return 'Nalaganje lokalnega OCR jedra...';
        if (s.includes('initializing')) return 'Priprava slovenskega OCR slovarja...';
        if (s.includes('recognizing')) return 'Branje teksta računa v brskalniku...';
        return status || 'Obdelava...';
    }

    function open(options = {}) {
        const host = document.getElementById('modalHost');
        if (!host) return;

        const knownItems = Array.isArray(options.items) ? options.items : [];
        const onConfirmDispatch = typeof options.onConfirmDispatch === 'function' ? options.onConfirmDispatch : () => {};
        const onSwitchToBarcode = typeof options.onSwitchToBarcode === 'function' ? options.onSwitchToBarcode : null;

        let stream = null;
        let closed = false;
        let torchOn = false;
        let busyOcr = false;
        let lastPreviewDataUrl = '';
        let parsedResult = null;
        let reviewEntries = [];

        const backdrop = document.createElement('div');
        backdrop.className = 'modal-backdrop';
        backdrop.innerHTML = `
            <div class="modal-dialog" role="dialog" aria-modal="true" aria-label="Skeniraj račun">
                <div class="modal-head">
                    <div>
                        <div class="row-gap" style="gap:8px;align-items:center;">
                            <h3 class="card-title" style="margin:0">Skeniranje računa (OCR)</h3>
                            <span class="pill ok" style="font-size:11px;padding:2px 8px;">🔒 100% lokalno v brskalniku</span>
                        </div>
                        <p class="muted" id="recHint" style="margin:2px 0 0">Slika ne zapusti tvoje naprave.</p>
                    </div>
                    <button type="button" class="btn btn-sm" id="recCloseBtn" aria-label="Zapri">✕</button>
                </div>
                <div class="modal-body">
                    ${onSwitchToBarcode ? `
                        <div class="scanner-mode-tabs">
                            <button type="button" class="chip" id="recModeBarcode">📊 Črtna koda</button>
                            <button type="button" class="chip active" id="recModeReceipt">🧾 Račun</button>
                        </div>
                    ` : ''}

                    <div id="recCapturePane">
                        <div class="scanner-viewport receipt-viewport" id="recViewportBox">
                            <video id="recVideo" autoplay playsinline muted></video>
                            <div class="scanner-frame receipt-frame"></div>
                            <div class="scanner-status-badge" id="recBadge">Postavi celoten račun v okvir ali naloži sliko</div>
                        </div>

                        <div id="recProgressWrap" style="margin-top:10px;" hidden>
                            <div class="muted" id="recProgressLabel">Priprava OCR...</div>
                            <div class="progress-track"><div class="progress-fill" id="recProgressFill" style="width:0%"></div></div>
                        </div>

                        <div class="row-gap" style="margin-top:12px;justify-content:space-between;">
                            <button type="button" class="btn btn-primary" id="recSnapBtn" style="flex:1;min-width:170px;">📸 Zajem in preberi račun</button>
                            <button type="button" class="btn" id="recFileBtn">🖼️ Slikaj / Naloži sliko</button>
                            <input type="file" id="recFileInput" accept="image/*" capture="environment" hidden>
                            <button type="button" class="btn btn-sm" id="recTorchBtn" hidden>🔦 Lučka</button>
                        </div>

                        <div style="margin-top:10px;text-align:right;">
                            <button type="button" class="btn btn-sm" id="recTogglePasteBtn">📝 Ali prilepi tekst računa</button>
                        </div>
                        <div id="recPasteBox" style="margin-top:10px;" hidden>
                            <textarea id="recPasteInput" rows="5" placeholder="Prilepi besedilo računa (SKU, Artikel ..., Račun št. ...)"></textarea>
                            <div class="row-gap" style="margin-top:8px;justify-content:flex-end;">
                                <button type="button" class="btn btn-primary btn-sm" id="recParsePasteBtn">Razčleni tekst</button>
                            </div>
                        </div>
                    </div>

                    <div id="recReviewPane" hidden></div>
                </div>
            </div>
        `;
        host.appendChild(backdrop);

        const video = backdrop.querySelector('#recVideo');
        const hintEl = backdrop.querySelector('#recHint');
        const badgeEl = backdrop.querySelector('#recBadge');
        const capturePane = backdrop.querySelector('#recCapturePane');
        const reviewPane = backdrop.querySelector('#recReviewPane');
        const progWrap = backdrop.querySelector('#recProgressWrap');
        const progLbl = backdrop.querySelector('#recProgressLabel');
        const progFill = backdrop.querySelector('#recProgressFill');
        const snapBtn = backdrop.querySelector('#recSnapBtn');
        const fileBtn = backdrop.querySelector('#recFileBtn');
        const fileInp = backdrop.querySelector('#recFileInput');
        const torchBtn = backdrop.querySelector('#recTorchBtn');
        const closeBtn = backdrop.querySelector('#recCloseBtn');

        function stopCamera() {
            if (stream) {
                stream.getTracks().forEach((t) => t.stop());
                stream = null;
            }
            if (video) video.srcObject = null;
        }

        function cleanup() {
            if (closed) return;
            closed = true;
            stopCamera();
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

        backdrop.querySelector('#recModeBarcode')?.addEventListener('click', () => {
            cleanup();
            onSwitchToBarcode();
        });

        backdrop.querySelector('#recTogglePasteBtn')?.addEventListener('click', () => {
            const box = backdrop.querySelector('#recPasteBox');
            if (box) box.hidden = !box.hidden;
        });

        backdrop.querySelector('#recParsePasteBtn')?.addEventListener('click', () => {
            const raw = backdrop.querySelector('#recPasteInput')?.value || '';
            showReviewFromText(raw, '');
        });

        function buildReviewEntries(parsed) {
            const list = (parsed && parsed.items) ? parsed.items : [];
            return list.map((line) => {
                const catalogMatch = knownItems.find((k) =>
                    k.sku === line.sku ||
                    ((k.barcodes || []).some((b) => String(b.barcode) === String(line.sku)))
                ) || null;
                const resolvedSku = catalogMatch ? catalogMatch.sku : line.sku;
                const availableSets = catalogMatch ? Number(catalogMatch.completeSets || 0) : 0;
                return {
                    sku: resolvedSku,
                    name: catalogMatch ? catalogMatch.name : line.name,
                    qty: Math.max(1, line.qty || 1),
                    price: line.price || '',
                    matched: !!catalogMatch,
                    availableSets,
                    shelf: catalogMatch ? (catalogMatch.primaryShelf || '—') : '',
                    checked: !!catalogMatch && availableSets > 0,
                };
            });
        }

        function showReviewFromText(rawText, previewDataUrl) {
            if (previewDataUrl) lastPreviewDataUrl = previewDataUrl;
            const parsed = parseReceiptText(rawText, knownItems);
            parsedResult = parsed || { receiptNo: '', receiptDate: '', barcode: '', items: [], rawText: String(rawText || '') };
            reviewEntries = buildReviewEntries(parsedResult);
            stopCamera();
            capturePane.hidden = true;
            reviewPane.hidden = false;
            renderReviewPane();
        }

        function renderReviewPane() {
            const selectedCount = reviewEntries.filter((e) => e.checked).length;
            reviewPane.innerHTML = `
                ${lastPreviewDataUrl ? `
                    <div class="row-gap" style="margin-bottom:10px;align-items:flex-start;">
                        <img src="${lastPreviewDataUrl}" alt="Predogled računa" class="receipt-preview-thumb">
                        <div style="flex:1;min-width:190px;">
                            <div class="field" style="margin-bottom:8px;">
                                <label for="recNumInput">Št. računa / dobavnice</label>
                                <input id="recNumInput" type="text" value="${escHtml(parsedResult.receiptNo || '')}">
                            </div>
                            <div class="muted">Prepoznanih vrstic: <strong>${reviewEntries.length}</strong>${parsedResult.receiptDate ? ` · Datum: ${escHtml(parsedResult.receiptDate)}` : ''}</div>
                        </div>
                    </div>
                ` : `
                    <div class="field">
                        <label for="recNumInput">Št. računa / dobavnice</label>
                        <input id="recNumInput" type="text" value="${escHtml(parsedResult.receiptNo || '')}">
                    </div>
                `}

                <div class="table-wrap" style="margin-bottom:12px;">
                    <table>
                        <thead><tr><th></th><th>Artikel / SKU</th><th>Zaloga</th><th>Kol. za izdajo</th></tr></thead>
                        <tbody id="recItemsTbody">
                            ${reviewEntries.length === 0
                                ? '<tr><td colspan="4" class="muted">V besedilu ni bilo zaznanih 7-mestnih šifer artiklov. Popravi tekst spodaj ali ponovi zajem.</td></tr>'
                                : reviewEntries.map((en, idx) => `
                                    <tr>
                                        <td><input type="checkbox" data-rchk="${idx}" ${en.checked ? 'checked' : ''} ${!en.matched ? 'disabled' : ''} style="width:auto;"></td>
                                        <td>
                                            <div class="sku-code">${escHtml(en.sku)}</div>
                                            <div><strong>${escHtml(en.name)}</strong></div>
                                            ${en.price ? `<div class="muted">${escHtml(en.price)} €</div>` : ''}
                                        </td>
                                        <td>
                                            ${en.matched
                                                ? `<span class="pill ${en.availableSets > 0 ? 'ok' : 'danger'}">${en.availableSets} kompl.</span><div class="muted">${escHtml(en.shelf)}</div>`
                                                : '<span class="pill warn">Ni v katalogu</span>'}
                                        </td>
                                        <td>
                                            <div class="qty-ctrl">
                                                <button type="button" class="btn btn-sm" data-rdec="${idx}">−</button>
                                                <input type="number" min="1" value="${en.qty}" data-rqty="${idx}" style="max-width:64px;">
                                                <button type="button" class="btn btn-sm" data-rinc="${idx}">+</button>
                                            </div>
                                        </td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>

                <details style="margin-bottom:12px;">
                    <summary class="muted" style="cursor:pointer;">Prikaži / uredi prebran tekst (OCR)</summary>
                    <textarea id="recRawEdit" rows="5" style="margin-top:8px;">${escHtml(parsedResult.rawText || '')}</textarea>
                    <div class="row-gap" style="margin-top:6px;justify-content:flex-end;">
                        <button type="button" class="btn btn-sm" id="recReparseBtn">🔄 Ponovno razčleni tekst</button>
                    </div>
                </details>

                <div class="row-gap" style="justify-content:space-between;">
                    <button type="button" class="btn" id="recRetakeBtn">📸 Nov zajem</button>
                    <button type="button" class="btn btn-success" id="recConfirmBtn" ${selectedCount === 0 ? 'disabled' : ''}>Dodaj v Izdajo (${selectedCount})</button>
                </div>
            `;

            reviewPane.querySelector('#recNumInput')?.addEventListener('input', (e) => {
                parsedResult.receiptNo = e.target.value;
            });
            reviewPane.querySelector('#recReparseBtn')?.addEventListener('click', () => {
                const edited = reviewPane.querySelector('#recRawEdit')?.value || '';
                showReviewFromText(edited, '');
            });
            reviewPane.querySelector('#recRetakeBtn')?.addEventListener('click', () => {
                reviewPane.hidden = true;
                capturePane.hidden = false;
                progWrap.hidden = true;
                startCamera();
            });
            reviewPane.querySelector('#recItemsTbody')?.addEventListener('change', (e) => {
                const chk = e.target.closest('input[data-rchk]');
                if (chk) {
                    const en = reviewEntries[Number(chk.dataset.rchk)];
                    if (en) en.checked = chk.checked;
                    renderReviewPane();
                    return;
                }
                const inp = e.target.closest('input[data-rqty]');
                if (inp) {
                    const en = reviewEntries[Number(inp.dataset.rqty)];
                    if (en) en.qty = Math.max(1, parseInt(inp.value, 10) || 1);
                }
            });
            reviewPane.querySelector('#recItemsTbody')?.addEventListener('click', (e) => {
                const dec = e.target.closest('button[data-rdec]');
                if (dec) {
                    const en = reviewEntries[Number(dec.dataset.rdec)];
                    if (en && en.qty > 1) { en.qty--; renderReviewPane(); }
                    return;
                }
                const inc = e.target.closest('button[data-rinc]');
                if (inc) {
                    const en = reviewEntries[Number(inc.dataset.rinc)];
                    if (en) { en.qty++; renderReviewPane(); }
                }
            });
            reviewPane.querySelector('#recConfirmBtn')?.addEventListener('click', () => {
                const picked = reviewEntries.filter((e) => e.checked && e.matched);
                if (picked.length === 0) return;
                onConfirmDispatch({
                    receiptNo: String(parsedResult.receiptNo || '').trim(),
                    receiptDate: parsedResult.receiptDate || '',
                    items: picked,
                });
                cleanup();
            });
        }

        async function runOcrOnElement(srcEl, w, h) {
            if (busyOcr) return;
            busyOcr = true;
            snapBtn.disabled = true;
            fileBtn.disabled = true;
            progWrap.hidden = false;
            progFill.style.width = '5%';
            progLbl.textContent = 'Priprava slike v brskalniku...';

            try {
                const procCanvas = preprocessImageToCanvas(srcEl, w, h);
                const previewUrl = procCanvas.toDataURL('image/jpeg', 0.82);

                const worker = await getOcrWorker((m) => {
                    if (closed) return;
                    progLbl.textContent = translateTesseractStatus(m.status);
                    if (typeof m.progress === 'number') {
                        progFill.style.width = `${Math.max(8, Math.round(m.progress * 100))}%`;
                    }
                });

                const out = await worker.recognize(procCanvas);
                if (closed) return;
                const text = (out && out.data && out.data.text) ? out.data.text : '';
                if (window.SkladisceBarcodeScanner) {
                    window.SkladisceBarcodeScanner.playBeep(Boolean(text.trim()));
                }
                showReviewFromText(text, previewUrl);
            } catch (err) {
                progLbl.textContent = (err && err.message) ? err.message : 'Napaka pri lokalnem branju računa.';
                if (window.SkladisceBarcodeScanner) window.SkladisceBarcodeScanner.playBeep(false);
            } finally {
                busyOcr = false;
                if (snapBtn) snapBtn.disabled = false;
                if (fileBtn) fileBtn.disabled = false;
            }
        }

        snapBtn.addEventListener('click', () => {
            if (!video || video.readyState < 2 || !video.videoWidth) {
                fileInp.click();
                return;
            }
            runOcrOnElement(video, video.videoWidth, video.videoHeight);
        });

        fileBtn.addEventListener('click', () => fileInp.click());
        fileInp.addEventListener('change', async () => {
            const file = fileInp.files && fileInp.files[0];
            fileInp.value = '';
            if (!file) return;
            try {
                const url = URL.createObjectURL(file);
                const img = new Image();
                await new Promise((res, rej) => {
                    img.onload = res;
                    img.onerror = rej;
                    img.src = url;
                });
                URL.revokeObjectURL(url);
                await runOcrOnElement(img, img.width, img.height);
            } catch {
                badgeEl.textContent = 'Napaka pri nalaganju slike.';
            }
        });

        async function startCamera() {
            if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
                hintEl.textContent = 'Kamera v živo ni na voljo – uporabi 🖼️ Slikaj / Naloži sliko.';
                badgeEl.textContent = 'Kamera ni podprta (uporabi gumb za sliko spodaj)';
                return;
            }
            try {
                stream = await navigator.mediaDevices.getUserMedia({
                    video: {
                        facingMode: { ideal: 'environment' },
                        width: { ideal: 1920 },
                        height: { ideal: 1080 },
                    },
                    audio: false,
                });
                video.srcObject = stream;
                await video.play();
                hintEl.textContent = 'Slika in branje računa potekata 100% lokalno v brskalniku.';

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
            } catch {
                hintEl.textContent = 'Dostop do kamere zavrnjen – naloži fotografijo računa.';
                badgeEl.textContent = 'Kamera ni dostopna (uporabi 🖼️ Slikaj / Naloži sliko)';
            }
        }

        startCamera();
    }

    window.SkladisceReceiptScanner = {
        open,
        parseReceiptText,
    };
})();
