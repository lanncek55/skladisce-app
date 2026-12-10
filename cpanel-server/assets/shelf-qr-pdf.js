((globalScope) => {
    'use strict';

    const LETTERS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('');
    const RACKS = [0, 1, 2, 3, 4, 5];
    const MAX_SHELVES = 6; // Polica 0..5 -> max A/0/0..Z/5/5
    const PAGE_PT = 170.08; // 60 mm x 60 mm (60 * 72 / 25.4)

    // Standardne Adobe Helvetica-Bold širine znakov (v 1/1000 em) za natančno sredinjenje
    const HELVETICA_BOLD_WIDTHS = {
        ' ': 278, '/': 278, '|': 333, '-': 333, ':': 333,
        '0': 556, '1': 556, '2': 556, '3': 556, '4': 556,
        '5': 556, '6': 556, '7': 556, '8': 556, '9': 556,
        'A': 722, 'B': 722, 'C': 722, 'D': 722, 'E': 667, 'F': 611,
        'G': 778, 'H': 722, 'I': 278, 'J': 556, 'K': 722, 'L': 611,
        'M': 833, 'N': 722, 'O': 778, 'P': 667, 'Q': 778, 'R': 722,
        'S': 667, 'T': 611, 'U': 722, 'V': 667, 'W': 944, 'X': 667,
        'Y': 667, 'Z': 611,
    };

    let zxingLoadPromise = null;

    function clampInt(v, min, max, fallback) {
        const n = Number.parseInt(v, 10);
        if (!Number.isFinite(n)) return fallback;
        return Math.max(min, Math.min(max, n));
    }

    function normalizeLetter(ch, fallback = 'A') {
        const up = String(ch ?? '').trim().toUpperCase();
        return LETTERS.includes(up) ? up : fallback;
    }

    function applyRange(layout, opts = {}) {
        const base = layout && typeof layout === 'object' ? layout : {};
        let lFrom = normalizeLetter(opts.letterFrom ?? base.letterFrom ?? 'A', 'A');
        let lTo = normalizeLetter(opts.letterTo ?? base.letterTo ?? 'R', 'R');
        if (lFrom > lTo) [lFrom, lTo] = [lTo, lFrom];

        let rFrom = clampInt(opts.rackFrom ?? base.rackFrom, 0, 5, 0);
        let rTo = clampInt(opts.rackTo ?? base.rackTo, 0, 5, 3);
        if (rFrom > rTo) [rFrom, rTo] = [rTo, rFrom];

        const defShelves = clampInt(opts.defaultShelves ?? base.defaultShelves, 1, MAX_SHELVES, 3);
        const racks = {};
        const idxFrom = LETTERS.indexOf(lFrom);
        const idxTo = LETTERS.indexOf(lTo);

        for (let i = idxFrom; i <= idxTo; i++) {
            const l = LETTERS[i];
            for (let r = rFrom; r <= rTo; r++) {
                racks[`${l}/${r}`] = defShelves;
            }
        }

        return {
            letterFrom: lFrom,
            letterTo: lTo,
            rackFrom: rFrom,
            rackTo: rTo,
            defaultShelves: defShelves,
            racks,
        };
    }

    function createDefaultLayout() {
        return applyRange({}, {
            letterFrom: 'A',
            letterTo: 'R',
            rackFrom: 0,
            rackTo: 3,
            defaultShelves: 3,
        });
    }

    function sanitizeLayout(raw) {
        if (!raw || typeof raw !== 'object') {
            return createDefaultLayout();
        }
        let lFrom = normalizeLetter(raw.letterFrom, 'A');
        let lTo = normalizeLetter(raw.letterTo, 'R');
        if (lFrom > lTo) [lFrom, lTo] = [lTo, lFrom];

        let rFrom = clampInt(raw.rackFrom, 0, 5, 0);
        let rTo = clampInt(raw.rackTo, 0, 5, 3);
        if (rFrom > rTo) [rFrom, rTo] = [rTo, rFrom];

        const defShelves = clampInt(raw.defaultShelves, 1, MAX_SHELVES, 3);
        const racks = {};
        if (raw.racks && typeof raw.racks === 'object') {
            for (const [key, val] of Object.entries(raw.racks)) {
                const m = /^([A-Z])\/([0-5])$/.exec(String(key).trim().toUpperCase());
                if (!m) continue;
                const count = clampInt(val, 0, MAX_SHELVES, 0);
                if (count > 0) {
                    racks[`${m[1]}/${m[2]}`] = count;
                }
            }
        }

        return {
            letterFrom: lFrom,
            letterTo: lTo,
            rackFrom: rFrom,
            rackTo: rTo,
            defaultShelves: defShelves,
            racks,
        };
    }

    function cloneLayout(layout) {
        return sanitizeLayout(layout);
    }

    function getRackCount(layout, letter, rack) {
        const l = normalizeLetter(letter, '');
        const r = clampInt(rack, 0, 5, -1);
        if (!l || r < 0) return 0;
        return clampInt(layout?.racks?.[`${l}/${r}`], 0, MAX_SHELVES, 0);
    }

    function setRackShelves(layout, letter, rack, count) {
        const next = cloneLayout(layout);
        const l = normalizeLetter(letter, '');
        const r = clampInt(rack, 0, 5, -1);
        if (!l || r < 0) return next;
        const c = clampInt(count, 0, MAX_SHELVES, 0);
        const key = `${l}/${r}`;
        if (c > 0) {
            next.racks[key] = c;
        } else {
            delete next.racks[key];
        }
        return next;
    }

    function setLetterAllRacks(layout, letter, count) {
        const next = cloneLayout(layout);
        const l = normalizeLetter(letter, '');
        if (!l) return next;
        const c = clampInt(count, 0, MAX_SHELVES, 0);
        const activeRacks = RACKS.filter((r) => getRackCount(next, l, r) > 0);
        const targets = activeRacks.length > 0
            ? activeRacks
            : RACKS.filter((r) => r >= next.rackFrom && r <= next.rackTo);

        for (const r of targets) {
            const key = `${l}/${r}`;
            if (c > 0) next.racks[key] = c;
            else delete next.racks[key];
        }
        return next;
    }

    function toggleLetter(layout, letter) {
        const next = cloneLayout(layout);
        const l = normalizeLetter(letter, '');
        if (!l) return next;
        const hasAny = RACKS.some((r) => getRackCount(next, l, r) > 0);
        if (hasAny) {
            for (const r of RACKS) delete next.racks[`${l}/${r}`];
        } else {
            for (let r = next.rackFrom; r <= next.rackTo; r++) {
                next.racks[`${l}/${r}`] = next.defaultShelves;
            }
        }
        return next;
    }

    function clearLayout(layout) {
        const next = cloneLayout(layout);
        next.racks = {};
        return next;
    }

    function getActiveLetters(layout) {
        return LETTERS.filter((l) => RACKS.some((r) => getRackCount(layout, l, r) > 0));
    }

    function getShelfCodesForRack(letter, rack, count) {
        const l = normalizeLetter(letter, '');
        const r = clampInt(rack, 0, 5, -1);
        const c = clampInt(count, 0, MAX_SHELVES, 0);
        if (!l || r < 0 || c <= 0) return [];
        const out = [];
        for (let s = 0; s < c; s++) {
            out.push(`${l}/${r}/${s}`);
        }
        return out;
    }

    function buildShelfCodes(layout, onlyLetter = null) {
        const targetLetters = onlyLetter ? [normalizeLetter(onlyLetter, '')].filter(Boolean) : LETTERS;
        const out = [];
        for (const l of targetLetters) {
            for (const r of RACKS) {
                const cnt = getRackCount(layout, l, r);
                for (let s = 0; s < cnt; s++) {
                    out.push(`${l}/${r}/${s}`);
                }
            }
        }
        return out;
    }

    function parseShelfCode(raw) {
        const cleaned = String(raw ?? '')
            .trim()
            .replace(/^(?:REGAL|LOC|SHELF|SKLADISCE:LOC):/i, '')
            .trim()
            .toUpperCase();
        const m = /^([A-Z])\/([0-5])\/([0-5])$/.exec(cleaned);
        if (!m) return null;
        const letter = m[1];
        const rack = Number(m[2]);
        const shelf = Number(m[3]);
        const rackKey = `${letter}/${rack}`;
        return {
            letter,
            rack,
            shelf,
            rackKey,
            code: cleaned,
            qrContent: `REGAL:${cleaned}`,
            headerText: `REGAL ${rackKey}  |  POLICA ${shelf}`,
        };
    }

    function absAssetUrl(rel) {
        try {
            return new URL(rel, globalScope.location.href).href;
        } catch {
            return rel;
        }
    }

    async function ensureZxing(overrideZxing = null) {
        if (overrideZxing && overrideZxing.QRCodeEncoder) return overrideZxing;
        if (globalScope.ZXing && globalScope.ZXing.QRCodeEncoder) return globalScope.ZXing;
        if (typeof require === 'function' && typeof module !== 'undefined' && module.exports) {
            const z = require('./vendor/zxing/zxing.min.js');
            if (z && z.QRCodeEncoder) return z;
        }
        if (typeof document === 'undefined') {
            throw new Error('Knjižnica ZXing za generiranje QR kod ni na voljo.');
        }
        if (!zxingLoadPromise) {
            zxingLoadPromise = new Promise((resolve, reject) => {
                const s = document.createElement('script');
                s.src = absAssetUrl('assets/vendor/zxing/zxing.min.js');
                s.async = true;
                s.onload = () => {
                    if (globalScope.ZXing && globalScope.ZXing.QRCodeEncoder) {
                        resolve(globalScope.ZXing);
                    } else {
                        reject(new Error('Knjižnica ZXing se ni pravilno naložila.'));
                    }
                };
                s.onerror = () => reject(new Error('Prenos knjižnice ZXing za QR kode ni uspel.'));
                document.head.appendChild(s);
            });
        }
        return zxingLoadPromise;
    }

    function encodeQrMatrix(text, zxing) {
        if (!zxing || !zxing.QRCodeEncoder || !zxing.QRCodeDecoderErrorCorrectionLevel) {
            throw new Error('ZXing QRCodeEncoder ni inicializiran.');
        }
        const qr = zxing.QRCodeEncoder.encode(text, zxing.QRCodeDecoderErrorCorrectionLevel.M, null);
        const matrix = qr.getMatrix();
        const size = matrix.getWidth();
        return {
            size,
            isDark(x, y) {
                return matrix.get(x, y) === 1;
            },
        };
    }

    function measureTextWidthPt(text, fontSizePt) {
        let units = 0;
        for (let i = 0; i < text.length; i++) {
            units += HELVETICA_BOLD_WIDTHS[text[i]] || 600;
        }
        return (units * fontSizePt) / 1000;
    }

    function buildHorizontalRuns(matrix) {
        const size = matrix.size;
        const runs = [];
        for (let y = 0; y < size; y++) {
            let x = 0;
            while (x < size) {
                if (!matrix.isDark(x, y)) {
                    x++;
                    continue;
                }
                const startX = x;
                while (x < size && matrix.isDark(x, y)) {
                    x++;
                }
                runs.push({ y, x: startX, len: x - startX });
            }
        }
        return runs;
    }

    function escapeXml(str) {
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    function renderLabelSvg(shelfCode, zxing) {
        const parsed = parseShelfCode(shelfCode);
        if (!parsed) return '';
        const qr = encodeQrMatrix(parsed.qrContent, zxing);
        const modSize = 104 / qr.size;
        const qrLeft = (PAGE_PT - 104) / 2;
        const qrTop = 31;
        const runs = buildHorizontalRuns(qr);
        const rects = runs.map((r) => {
            const rx = (qrLeft + r.x * modSize).toFixed(2);
            const ry = (qrTop + r.y * modSize).toFixed(2);
            const rw = (r.len * modSize).toFixed(2);
            const rh = (modSize + 0.04).toFixed(2);
            return `<rect x="${rx}" y="${ry}" width="${rw}" height="${rh}" fill="#000000"/>`;
        }).join('');

        const cx = (PAGE_PT / 2).toFixed(2);
        return `
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${PAGE_PT} ${PAGE_PT}" width="100%" height="100%" role="img" aria-label="QR nalepka ${escapeXml(parsed.code)}">
                <rect x="0" y="0" width="${PAGE_PT}" height="${PAGE_PT}" fill="#ffffff"/>
                <rect x="6" y="6" width="158.08" height="158.08" fill="#ffffff" stroke="#000000" stroke-width="1.2"/>
                <rect x="6" y="6" width="158.08" height="20" fill="#000000"/>
                <text x="${cx}" y="19.5" text-anchor="middle" fill="#ffffff" font-family="Helvetica,Arial,sans-serif" font-weight="700" font-size="9.5">${escapeXml(parsed.headerText)}</text>
                ${rects}
                <text x="${cx}" y="157" text-anchor="middle" fill="#000000" font-family="Helvetica,Arial,sans-serif" font-weight="700" font-size="23">${escapeXml(parsed.code)}</text>
            </svg>
        `.trim();
    }

    function escapePdfLiteral(str) {
        return String(str)
            .replace(/\\/g, '\\\\')
            .replace(/\(/g, '\\(')
            .replace(/\)/g, '\\)');
    }

    function buildPageContentStream(parsed, zxing) {
        const qr = encodeQrMatrix(parsed.qrContent, zxing);
        const qrSize = 104;
        const modSize = qrSize / qr.size;
        const qrLeft = (PAGE_PT - qrSize) / 2;
        const qrTop = 31;
        const runs = buildHorizontalRuns(qr);

        const parts = [];
        // Bela podlaga strani 60x60 mm
        parts.push(`1 g\n0 0 ${PAGE_PT.toFixed(2)} ${PAGE_PT.toFixed(2)} re f\n`);

        // Crni zunanji okvir (6 pt rob na vsaki strani)
        parts.push(`0 G\n1.2 w\n6.00 6.00 ${(PAGE_PT - 12).toFixed(2)} ${(PAGE_PT - 12).toFixed(2)} re S\n`);

        // Zgornja polna crna glava (topY 6..26 => pdfY 144.08..164.08)
        const headPdfY = (PAGE_PT - 26).toFixed(2);
        parts.push(`0 g\n6.00 ${headPdfY} ${(PAGE_PT - 12).toFixed(2)} 20.00 re f\n`);

        // Bel napis v glavi: REGAL A/0  |  POLICA 0
        const headFont = 9.5;
        const headX = Math.max(8, (PAGE_PT - measureTextWidthPt(parsed.headerText, headFont)) / 2);
        const headBaselinePdfY = PAGE_PT - 19.5;
        parts.push(
            `BT\n1 g\n/F1 ${headFont.toFixed(2)} Tf\n1 0 0 1 ${headX.toFixed(2)} ${headBaselinePdfY.toFixed(2)} Tm\n(${escapePdfLiteral(parsed.headerText)}) Tj\nET\n`
        );

        // QR moduli kot crni vektorski pravokotniki (y=0 je zgoraj -> pdfY = PAGE_PT - topY - modSize)
        parts.push('0 g\n');
        for (let i = 0; i < runs.length; i++) {
            const r = runs[i];
            const rectX = qrLeft + r.x * modSize;
            const rectTopY = qrTop + r.y * modSize;
            const rectH = modSize + 0.04;
            const rectPdfY = PAGE_PT - rectTopY - rectH;
            const rectW = r.len * modSize;
            parts.push(`${rectX.toFixed(2)} ${rectPdfY.toFixed(2)} ${rectW.toFixed(2)} ${rectH.toFixed(2)} re\n`);
        }
        parts.push('f\n');

        // Spodnji velik napis: A/0/0
        const codeFont = 23;
        const codeX = Math.max(8, (PAGE_PT - measureTextWidthPt(parsed.code, codeFont)) / 2);
        const codeBaselinePdfY = PAGE_PT - 157;
        parts.push(
            `BT\n0 g\n/F1 ${codeFont.toFixed(2)} Tf\n1 0 0 1 ${codeX.toFixed(2)} ${codeBaselinePdfY.toFixed(2)} Tm\n(${escapePdfLiteral(parsed.code)}) Tj\nET\n`
        );

        return parts.join('');
    }

    function buildPdfBytes(shelfCodes, zxing) {
        const parsedItems = (Array.isArray(shelfCodes) ? shelfCodes : [])
            .map(parseShelfCode)
            .filter(Boolean);
        if (parsedItems.length === 0) {
            throw new Error('Izberi vsaj eno polico za generiranje PDF.');
        }

        const objects = [];
        const addObj = (id, bodyStr) => {
            objects[id] = `${id} 0 obj\n${bodyStr}\nendobj\n`;
        };

        const kidsRefs = [];
        for (let i = 0; i < parsedItems.length; i++) {
            const pageId = 4 + i * 2;
            const contentId = pageId + 1;
            kidsRefs.push(`${pageId} 0 R`);

            const stream = buildPageContentStream(parsedItems[i], zxing);
            addObj(
                pageId,
                `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${PAGE_PT.toFixed(2)} ${PAGE_PT.toFixed(2)}] /Resources << /Font << /F1 3 0 R >> >> /Contents ${contentId} 0 R >>`
            );
            addObj(
                contentId,
                `<< /Length ${stream.length} >>\nstream\n${stream}endstream`
            );
        }

        addObj(1, '<< /Type /Catalog /Pages 2 0 R >>');
        addObj(2, `<< /Type /Pages /Count ${parsedItems.length} /Kids [ ${kidsRefs.join(' ')} ] >>`);
        addObj(3, '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>');

        const chunks = ['%PDF-1.4\n'];
        let offset = chunks[0].length;
        const offsets = [0];

        for (let id = 1; id < objects.length; id++) {
            offsets[id] = offset;
            chunks.push(objects[id]);
            offset += objects[id].length;
        }

        const xrefStart = offset;
        const xrefLines = [`xref\n0 ${objects.length}\n0000000000 65535 f \n`];
        for (let id = 1; id < objects.length; id++) {
            xrefLines.push(`${String(offsets[id]).padStart(10, '0')} 00000 n \n`);
        }
        chunks.push(xrefLines.join(''));
        chunks.push(`trailer\n<< /Size ${objects.length} /Root 1 0 R >>\nstartxref\n${xrefStart}\n%%EOF\n`);

        const fullAscii = chunks.join('');
        const bytes = new Uint8Array(fullAscii.length);
        for (let i = 0; i < fullAscii.length; i++) {
            bytes[i] = fullAscii.charCodeAt(i) & 0xff;
        }
        return bytes;
    }

    async function downloadPdf(shelfCodes, filename = '') {
        const zxing = await ensureZxing();
        const bytes = buildPdfBytes(shelfCodes, zxing);
        const blob = new Blob([bytes], { type: 'application/pdf' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = filename || `QR_Nalepke_Regali_6x6cm_${shelfCodes.length}x.pdf`;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 15000);
        return bytes.length;
    }

    async function openPdfInNewTab(shelfCodes) {
        const zxing = await ensureZxing();
        const bytes = buildPdfBytes(shelfCodes, zxing);
        const blob = new Blob([bytes], { type: 'application/pdf' });
        const url = URL.createObjectURL(blob);
        const win = globalScope.open ? globalScope.open(url, '_blank', 'noopener') : null;
        if (!win) {
            const a = document.createElement('a');
            a.href = url;
            a.download = `QR_Nalepke_Regali_6x6cm_${shelfCodes.length}x.pdf`;
            document.body.appendChild(a);
            a.click();
            a.remove();
        }
        setTimeout(() => URL.revokeObjectURL(url), 60000);
        return bytes.length;
    }

    const api = {
        LETTERS,
        RACKS,
        MAX_SHELVES,
        PAGE_PT,
        createDefaultLayout,
        sanitizeLayout,
        applyRange,
        getRackCount,
        setRackShelves,
        setLetterAllRacks,
        toggleLetter,
        clearLayout,
        getActiveLetters,
        getShelfCodesForRack,
        buildShelfCodes,
        parseShelfCode,
        ensureZxing,
        encodeQrMatrix,
        renderLabelSvg,
        buildPdfBytes,
        downloadPdf,
        openPdfInNewTab,
    };

    globalScope.SkladisceShelfQrPdf = api;
    if (typeof module !== 'undefined' && module.exports) {
        module.exports = api;
    }
})(typeof window !== 'undefined' ? window : globalThis);
