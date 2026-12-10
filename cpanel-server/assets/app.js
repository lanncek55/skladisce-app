(() => {
    'use strict';

    const THEME_KEY = 'skladisce_theme_v1';
    const AUDIT_DRAFT_KEY = 'skladisce_audit_draft_v1';
    const SHELF_QR_LAYOUT_KEY = 'skladisce_shelf_qr_layout_v1';
    const VALID_TABS = ['pregled', 'izdaja', 'inventura', 'zaloga', 'zemljevid', 'police', 'premiki', 'uporabniki'];

    function getTabFromHash() {
        const raw = String(window.location.hash || '').replace(/^#/, '').trim().toLowerCase();
        return VALID_TABS.includes(raw) ? raw : 'pregled';
    }

    function loadShelfQrLayout() {
        const helper = window.SkladisceShelfQrPdf;
        try {
            const raw = localStorage.getItem(SHELF_QR_LAYOUT_KEY);
            if (raw && helper) {
                return helper.sanitizeLayout(JSON.parse(raw));
            }
        } catch {
            // Ignored
        }
        return helper ? helper.createDefaultLayout() : {
            letterFrom: 'A', letterTo: 'R', rackFrom: 0, rackTo: 3, defaultShelves: 3, racks: {},
        };
    }

    function saveShelfQrLayout(layout) {
        state.shelfQrLayout = layout;
        try {
            localStorage.setItem(SHELF_QR_LAYOUT_KEY, JSON.stringify(layout));
        } catch {
            // Storage quota ignored
        }
    }

    function extractShelfQrCode(raw) {
        if (window.SkladisceShelfQrPdf) {
            const parsed = window.SkladisceShelfQrPdf.parseShelfCode(raw);
            if (parsed) return parsed.code;
        }
        const cleaned = String(raw || '')
            .trim()
            .replace(/^(?:REGAL|LOC|SHELF|SKLADISCE:LOC):/i, '')
            .trim()
            .toUpperCase();
        return /^[A-Z]\/[0-5]\/[0-5]$/.test(cleaned) ? cleaned : null;
    }

    const state = {
        loading: true,
        needsSetup: false,
        user: null,
        csrfToken: '',
        syncMeta: null,
        syncDirtyNotice: false,
        theme: localStorage.getItem(THEME_KEY) === 'light' ? 'light' : 'dark',
        activeTab: 'pregled', // pregled | izdaja | inventura | zaloga | police | premiki | uporabniki

        dashboard: null,
        warehouses: [],
        items: [],
        logs: [],
        barcodes: [],
        replenishments: [],
        mixedBoxes: [],
        policeSubTab: 'replenish', // replenish | mixed | warehouses | qrlabels
        shelfQrLayout: loadShelfQrLayout(),
        shelfQrPreviewCode: '',

        adminUsers: [],
        adminTokens: [],
        securityLog: null,
        appRelease: null,

        // Izdaja
        dispatchQuery: '',
        dispatchCart: [],
        dispatchReceiptNo: '',
        dispatchNote: '',
        lastDispatchReceipt: null,

        // Inventura
        auditWhFilter: 'all',
        auditShelfFilter: 'all',
        auditStatusFilter: 'all',
        auditSearch: '',
        auditNote: '',
        auditMap: {},
        auditCompletedShelves: [],
        auditUndoStack: [],

        // Zaloga
        invQuery: '',
        invWhFilter: 'all',
        invChipFilter: 'all', // all | low | incomplete
        invSortKey: 'name', // sku | name | completeSets | primaryShelf | lastUpdated
        invSortDir: 'asc',

        // Zemljevid regalov
        mapRowLetter: '', // '' auto-pick | ALL | OTHER | A..Z
        mapFilter: 'all', // all | occupied | empty | attention
        mapQuery: '',

        // Premiki
        logsQuery: '',
        logsType: 'all',

        // Modal tracking
        modalOpen: false,
        activeDetailSku: null,
    };

    document.documentElement.setAttribute('data-theme', state.theme);

    const appRoot = document.getElementById('appRoot');
    const toastHost = document.getElementById('toastHost');
    const modalHost = document.getElementById('modalHost');
    let pollTimer = null;
    let activeAuditScanHandler = null;

    function esc(v) {
        return String(v ?? '')
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    function fmtDateTime(iso) {
        if (!iso) return '—';
        try {
            const d = new Date(iso);
            if (isNaN(d.getTime())) return String(iso).slice(0, 16);
            return d.toLocaleString('sl-SI', {
                day: '2-digit',
                month: '2-digit',
                year: 'numeric',
                hour: '2-digit',
                minute: '2-digit',
            });
        } catch {
            return String(iso).slice(0, 16);
        }
    }

    function showToast(msg, kind = 'ok') {
        const el = document.createElement('div');
        el.className = `toast ${kind === 'err' ? 'err' : 'ok'}`;
        el.textContent = msg;
        toastHost.appendChild(el);
        setTimeout(() => el.remove(), 4200);
    }

    async function api(action, opts = {}) {
        const method = (opts.method || 'GET').toUpperCase();
        const headers = { Accept: 'application/json' };
        let url = `api.php?action=${encodeURIComponent(action)}`;
        if (opts.params) {
            for (const [k, v] of Object.entries(opts.params)) {
                url += `&${encodeURIComponent(k)}=${encodeURIComponent(v)}`;
            }
        }
        const fetchOpts = { method, credentials: 'same-origin', headers };
        if (method !== 'GET') {
            headers['Content-Type'] = 'application/json';
            if (state.csrfToken) headers['X-CSRF-Token'] = state.csrfToken;
            fetchOpts.body = JSON.stringify(opts.body || {});
        }
        const res = await fetch(url, fetchOpts);
        let data = {};
        try {
            data = await res.json();
        } catch {
            throw new Error(`Neveljaven odziv strežnika (${res.status})`);
        }
        if (res.status === 401 && state.user && action !== 'login') {
            state.user = null;
            state.csrfToken = '';
            closeModal();
            render();
            throw new Error(data.error || 'Seja je potekla. Ponovno se prijavi.');
        }
        if (!res.ok || data.ok === false) {
            throw new Error(data.error || `Napaka ${res.status}`);
        }
        return data;
    }

    function toggleTheme() {
        state.theme = state.theme === 'dark' ? 'light' : 'dark';
        localStorage.setItem(THEME_KEY, state.theme);
        document.documentElement.setAttribute('data-theme', state.theme);
        const btn = document.getElementById('btnThemeToggle');
        if (btn) btn.textContent = state.theme === 'dark' ? '☀️ Svetla tema' : '🌙 Temna tema';
    }

    function warehouseLabel(id) {
        const found = state.warehouses.find((w) => w.id === id);
        if (found) return found.name;
        if (id === 'trgovina') return 'Prodajalna (Police)';
        if (id === 'spodnje') return 'Spodnje skladišče';
        if (id === 'zgornje') return 'Zgornje skladišče';
        return id || 'Skladišče';
    }

    function collectLocationsForItem(it) {
        const out = [];
        for (const b of it.breakdown || []) {
            for (const l of b.locations || []) {
                out.push({
                    stockId: l.stockId || `${it.sku}_b${b.boxNum}_${l.name}`,
                    boxNum: b.boxNum,
                    shelf: l.name,
                    warehouse: l.warehouse,
                    count: l.count,
                    isPrimary: !!l.isPrimary,
                });
            }
        }
        return out;
    }

    function findItemByCodeOrQuery(rawCode) {
        const code = String(rawCode || '').trim();
        if (!code) return null;
        const lower = code.toLowerCase();
        const exactSku = state.items.find((i) => i.sku.toLowerCase() === lower);
        if (exactSku) return { item: exactSku, matchedBarcode: null };
        for (const it of state.items) {
            const bc = (it.barcodes || []).find((b) => String(b.barcode).toLowerCase() === lower);
            if (bc) return { item: it, matchedBarcode: bc };
        }
        return null;
    }

    function itemMatchesQuery(it, qLower) {
        if (!qLower) return true;
        if (it.sku.toLowerCase().includes(qLower)) return true;
        if (it.name.toLowerCase().includes(qLower)) return true;
        if ((it.primaryShelf || '').toLowerCase().includes(qLower)) return true;
        if ((it.category || '').toLowerCase().includes(qLower)) return true;
        if ((it.breakdown || []).some((b) => (b.locations || []).some((l) => (l.name || '').toLowerCase().includes(qLower)))) {
            return true;
        }
        return (it.barcodes || []).some((b) => String(b.barcode).toLowerCase().includes(qLower));
    }

    // --- AUDIT DRAFT PERSISTENCE ---
    function loadAuditDraft() {
        try {
            const raw = localStorage.getItem(AUDIT_DRAFT_KEY);
            if (!raw) return null;
            return JSON.parse(raw);
        } catch {
            return null;
        }
    }

    function saveAuditDraft() {
        try {
            const counted = {};
            const unexpectedRows = [];
            for (const [k, v] of Object.entries(state.auditMap)) {
                if (v.isCounted) {
                    counted[k] = v.countedCount;
                    if (v.isUnexpected) {
                        unexpectedRows.push({
                            stockId: v.stockId,
                            sku: v.sku,
                            name: v.name,
                            boxNum: v.boxNum,
                            boxTotal: v.boxTotal,
                            shelf: v.shelf,
                            warehouse: v.warehouse,
                            countedCount: v.countedCount,
                        });
                    }
                }
            }
            if (
                Object.keys(counted).length === 0 &&
                !state.auditNote.trim() &&
                state.auditCompletedShelves.length === 0 &&
                state.auditShelfFilter === 'all'
            ) {
                localStorage.removeItem(AUDIT_DRAFT_KEY);
                return;
            }
            localStorage.setItem(AUDIT_DRAFT_KEY, JSON.stringify({
                note: state.auditNote,
                activeShelf: state.auditShelfFilter,
                completedShelves: state.auditCompletedShelves,
                counted,
                unexpectedRows,
                savedAt: new Date().toISOString(),
            }));
        } catch {
            // Storage quota ignored
        }
    }

    function clearAuditDraft() {
        localStorage.removeItem(AUDIT_DRAFT_KEY);
    }

    function buildAuditRowsFromInventory() {
        const draft = Object.keys(state.auditMap).length === 0 ? loadAuditDraft() : null;
        if (draft && typeof draft.note === 'string' && !state.auditNote) {
            state.auditNote = draft.note;
        }
        if (draft && Array.isArray(draft.completedShelves)) {
            state.auditCompletedShelves = draft.completedShelves.slice();
        }
        if (draft && typeof draft.activeShelf === 'string' && draft.activeShelf && state.auditShelfFilter === 'all') {
            state.auditShelfFilter = draft.activeShelf;
        }
        const draftCounts = (draft && draft.counted) || {};

        const prevUnexpected = Object.values(state.auditMap).filter((r) => r.isUnexpected && r.isCounted);
        const draftUnexpected = Array.isArray(draft?.unexpectedRows) ? draft.unexpectedRows : [];

        const nextMap = {};
        for (const item of state.items) {
            for (const b of item.breakdown || []) {
                for (const loc of b.locations || []) {
                    const key = loc.stockId || `${item.sku}_b${b.boxNum}_${loc.name}`;
                    const prev = state.auditMap[key];
                    if (prev && prev.isCounted) {
                        nextMap[key] = {
                            ...prev,
                            name: item.name,
                            boxTotal: item.boxTotal,
                            barcodes: item.barcodes || [],
                            bookCount: loc.count,
                            isUnexpected: false,
                        };
                    } else if (draftCounts[key] !== undefined) {
                        nextMap[key] = {
                            stockId: key,
                            sku: item.sku,
                            name: item.name,
                            boxNum: b.boxNum,
                            boxTotal: item.boxTotal,
                            barcodes: item.barcodes || [],
                            shelf: loc.name,
                            warehouse: loc.warehouse,
                            bookCount: loc.count,
                            countedCount: Math.max(0, Number(draftCounts[key]) || 0),
                            isCounted: true,
                            isUnexpected: false,
                        };
                    } else {
                        nextMap[key] = {
                            stockId: key,
                            sku: item.sku,
                            name: item.name,
                            boxNum: b.boxNum,
                            boxTotal: item.boxTotal,
                            barcodes: item.barcodes || [],
                            shelf: loc.name,
                            warehouse: loc.warehouse,
                            bookCount: loc.count,
                            countedCount: loc.count,
                            isCounted: false,
                            isUnexpected: false,
                        };
                    }
                }
            }
        }

        const unexpectedList = prevUnexpected.length > 0 ? prevUnexpected : draftUnexpected;
        for (const u of unexpectedList) {
            if (!u || !u.stockId || nextMap[u.stockId]) continue;
            const art = state.items.find((i) => i.sku === u.sku);
            nextMap[u.stockId] = {
                stockId: u.stockId,
                sku: u.sku,
                name: art ? art.name : u.name,
                boxNum: Math.max(1, Number(u.boxNum) || 1),
                boxTotal: Math.max(1, art ? art.boxTotal : (Number(u.boxTotal) || 1)),
                barcodes: art ? (art.barcodes || []) : [],
                shelf: u.shelf,
                warehouse: u.warehouse || 'zgornje',
                bookCount: 0,
                countedCount: Math.max(0, Number(u.countedCount) || 0),
                isCounted: true,
                isUnexpected: true,
            };
        }
        state.auditMap = nextMap;
    }

    // --- CUSTOM MODAL FRAMEWORK (ZERO prompt/alert/confirm) ---
    function closeModal() {
        state.modalOpen = false;
        state.activeDetailSku = null;
        if (modalHost) modalHost.innerHTML = '';
        document.removeEventListener('keydown', onModalEsc);
    }

    function onModalEsc(e) {
        if (e.key === 'Escape' && state.modalOpen) {
            closeModal();
        }
    }

    function openModal({ title, subtitle = '', bodyHtml, footHtml = '', small = false, onMount = null }) {
        if (!modalHost) return;
        closeModal();
        state.modalOpen = true;
        modalHost.innerHTML = `
            <div class="modal-backdrop" id="customModalBackdrop">
                <div class="modal-dialog ${small ? 'modal-sm' : ''}" role="dialog" aria-modal="true" aria-label="${esc(title)}">
                    <div class="modal-head">
                        <div>
                            <h3 class="card-title" style="margin:0">${esc(title)}</h3>
                            ${subtitle ? `<p class="muted" style="margin:2px 0 0">${esc(subtitle)}</p>` : ''}
                        </div>
                        <button type="button" class="btn btn-sm" id="btnCloseCustomModal" aria-label="Zapri">✕</button>
                    </div>
                    <div class="modal-body" id="customModalBody">${bodyHtml}</div>
                    ${footHtml ? `<div class="modal-foot" id="customModalFoot">${footHtml}</div>` : ''}
                </div>
            </div>
        `;
        document.addEventListener('keydown', onModalEsc);
        document.getElementById('btnCloseCustomModal')?.addEventListener('click', closeModal);
        document.getElementById('customModalBackdrop')?.addEventListener('click', (e) => {
            if (e.target && e.target.id === 'customModalBackdrop') closeModal();
        });
        if (typeof onMount === 'function') onMount(modalHost);
    }

    function openConfirmModal({ title, message, confirmLabel = 'Potrdi', danger = false, onConfirm }) {
        openModal({
            title,
            small: true,
            bodyHtml: `<p style="margin:0">${esc(message)}</p>`,
            footHtml: `
                <button type="button" class="btn" id="btnConfirmCancel">Prekliči</button>
                <button type="button" class="btn ${danger ? 'btn-danger' : 'btn-primary'}" id="btnConfirmOk">${esc(confirmLabel)}</button>
            `,
            onMount: () => {
                document.getElementById('btnConfirmCancel')?.addEventListener('click', closeModal);
                document.getElementById('btnConfirmOk')?.addEventListener('click', async () => {
                    const btn = document.getElementById('btnConfirmOk');
                    if (btn) btn.disabled = true;
                    try {
                        await onConfirm();
                        closeModal();
                    } catch (err) {
                        if (btn) btn.disabled = false;
                        showToast(err.message || 'Napaka.', 'err');
                    }
                });
            },
        });
    }

    function openCameraScanner({ title, continuous = false, onDetected, onSwitchToReceipt = null }) {
        if (!window.SkladisceBarcodeScanner) {
            showToast('Skener ni na voljo.', 'err');
            return;
        }
        window.SkladisceBarcodeScanner.open({ title, continuous, onDetected, onSwitchToReceipt });
    }

    function openReceiptScannerForDispatch() {
        if (!window.SkladisceReceiptScanner) {
            showToast('Skener računov ni na voljo.', 'err');
            return;
        }
        window.SkladisceReceiptScanner.open({
            items: state.items,
            onSwitchToBarcode: () => openUniversalCameraScanner('barcode'),
            onConfirmDispatch: ({ receiptNo, items }) => {
                state.activeTab = 'izdaja';
                document.querySelectorAll('.tab-btn[data-tab]').forEach((b) => {
                    b.classList.toggle('active', b.dataset.tab === 'izdaja');
                });
                if (receiptNo && !state.dispatchReceiptNo.trim()) {
                    state.dispatchReceiptNo = receiptNo;
                }
                let addedQty = 0;
                const skipped = [];
                for (const line of items) {
                    const it = state.items.find((i) => i.sku === line.sku);
                    if (!it || it.completeSets <= 0) {
                        skipped.push(`${line.sku} (ni zaloge)`);
                        continue;
                    }
                    const uid = `${it.sku}__SET`;
                    const maxQty = it.completeSets;
                    const want = Math.max(1, line.qty || 1);
                    const existing = state.dispatchCart.find((c) => c.uid === uid);
                    if (existing) {
                        const nextQ = Math.min(maxQty, existing.qty + want);
                        addedQty += Math.max(0, nextQ - existing.qty);
                        existing.qty = nextQ;
                    } else {
                        const qty = Math.min(maxQty, want);
                        state.dispatchCart.push({
                            uid,
                            sku: it.sku,
                            name: it.name,
                            boxTotal: it.boxTotal,
                            mode: 'complete_set',
                            stockId: null,
                            boxNum: 1,
                            shelf: it.primaryShelf,
                            maxQty,
                            qty,
                        });
                        addedQty += qty;
                    }
                }
                renderTabContent();
                if (addedQty > 0) {
                    showToast(`Iz računa dodano v izdajo: ${addedQty} kos.`);
                }
                if (skipped.length > 0) {
                    showToast(`Brez zaloge: ${skipped.join(', ')}`, 'err');
                }
            },
        });
    }

    function openUniversalCameraScanner(initialMode = 'barcode') {
        if (initialMode === 'receipt') {
            openReceiptScannerForDispatch();
            return;
        }
        const isDispatch = state.activeTab === 'izdaja';
        openCameraScanner({
            title: isDispatch ? 'Skeniraj črtno kodo za izdajo' : 'Skeniraj črtno kodo',
            continuous: isDispatch,
            onSwitchToReceipt: openReceiptScannerForDispatch,
            onDetected: (code) => {
                const shelfQr = extractShelfQrCode(code);
                if (shelfQr) {
                    state.invQuery = shelfQr;
                    state.invChipFilter = 'all';
                    state.invWhFilter = 'all';
                    showToast(`Izbran regal: ${shelfQr}`);
                    switchTab('zaloga');
                    return;
                }
                const hit = findItemByCodeOrQuery(code);
                if (isDispatch) {
                    if (hit) addToDispatchCart(hit.item.sku, 'complete_set');
                    else {
                        showToast(`Neznana koda: ${code}`, 'err');
                        openPairUnknownBarcodeModal(code);
                    }
                    return;
                }
                if (hit) {
                    openArticleDetailModal(hit.item.sku);
                } else {
                    openPairUnknownBarcodeModal(code);
                }
            },
        });
    }

    // --- DATA LOADERS ---
    async function loadInventory() {
        const data = await api('inventory');
        state.items = data.items || [];
        state.warehouses = data.warehouses || [];
        if (data.syncMeta) state.syncMeta = data.syncMeta;
        state.syncDirtyNotice = false;
        buildAuditRowsFromInventory();
    }

    async function loadDashboard() {
        state.dashboard = await api('dashboard');
        if (state.dashboard.syncMeta) state.syncMeta = state.dashboard.syncMeta;
        updateTabBadges();
    }

    async function loadLogs() {
        const data = await api('logs', {
            params: {
                q: state.logsQuery,
                type: state.logsType,
                limit: 250,
            },
        });
        state.logs = data.logs || [];
        if (data.syncMeta) state.syncMeta = data.syncMeta;
    }

    async function loadPoliceData() {
        const [rep, mb] = await Promise.all([api('replenishments'), api('mixed_boxes')]);
        state.replenishments = rep.items || [];
        state.mixedBoxes = mb.items || [];
        updateTabBadges();
    }

    async function loadBarcodes() {
        const res = await api('barcodes');
        state.barcodes = res.items || [];
    }

    async function loadAppRelease() {
        state.appRelease = await api('app_update_check', { params: { currentVersionCode: 0 } });
    }

    async function loadAdminUsers() {
        if (!state.user || state.user.role !== 'admin') return;
        const [uRes, secRes] = await Promise.all([api('admin_users'), api('admin_security_log')]);
        state.adminUsers = uRes.users || [];
        state.adminTokens = uRes.tokens || [];
        state.securityLog = secRes;
    }

    async function refreshActiveData() {
        await loadInventory();
        if (state.activeTab === 'pregled') await loadDashboard();
        else if (state.activeTab === 'police') await loadPoliceData();
        else if (state.activeTab === 'premiki') await loadLogs();
        else if (state.activeTab === 'uporabniki') {
            await loadAppRelease();
            if (state.user?.role === 'admin') await loadAdminUsers();
        }
        updateTabBadges();
    }

    function startBackgroundPolling() {
        if (pollTimer) clearInterval(pollTimer);
        pollTimer = setInterval(async () => {
            if (!state.user || document.hidden || state.modalOpen) return;
            try {
                const st = await api('sync_status');
                const prevVer = state.syncMeta ? Number(state.syncMeta.dbVersion) : 0;
                const newVer = Number(st.dbVersion || 0);
                const prevWipeAt = state.syncMeta?.lastWipeAt || '';
                const remoteWiped = Boolean(st.lastWipeAt && st.lastWipeAt !== prevWipeAt);
                if (remoteWiped) {
                    state.auditMap = {};
                    state.auditNote = '';
                    state.auditCompletedShelves = [];
                    state.auditUndoStack = [];
                    clearAuditDraft();
                    state.dispatchCart = [];
                    state.syncMeta = st;
                    await refreshActiveData();
                    updateTopBarMeta();
                    renderTabContent();
                    showToast('Baza je bila izbrisana s strani skrbnika.');
                } else if (prevVer > 0 && newVer > prevVer) {
                    const hasDirtyAudit = Object.values(state.auditMap).some((r) => r.isCounted);
                    if (state.activeTab === 'inventura' && hasDirtyAudit) {
                        state.syncDirtyNotice = true;
                        updateTopBarMeta();
                    } else {
                        state.syncMeta = st;
                        await refreshActiveData();
                        updateTopBarMeta();
                        if (state.activeTab !== 'inventura' || !hasDirtyAudit) {
                            renderTabContent();
                        }
                    }
                }
            } catch {
                // Silent poll failure ignored offline
            }
        }, 20000);
    }

    async function bootstrap() {
        state.loading = true;
        render();
        try {
            const h = await api('health');
            state.needsSetup = !!h.needsSetup;
            if (!state.needsSetup) {
                try {
                    const me = await api('me');
                    state.user = me.user;
                    state.csrfToken = me.csrfToken || '';
                    state.syncMeta = me.syncMeta || null;
                    state.activeTab = getTabFromHash();
                    await Promise.all([loadInventory(), loadDashboard()]);
                    startBackgroundPolling();
                } catch {
                    state.user = null;
                }
            }
        } catch (err) {
            showToast(err.message || 'Napaka povezave s strežnikom.', 'err');
        } finally {
            state.loading = false;
            render();
        }
    }

    function updateTabBadges() {
        const cartQty = (state.dispatchCart || []).reduce((s, c) => s + (Number(c.qty) || 0), 0);
        const auditCount = Object.values(state.auditMap || {}).filter((r) => r.isCounted).length;
        const repPending = (state.replenishments && state.replenishments.length > 0)
            ? state.replenishments.filter((r) => r.status !== 'completed').length
            : Number(state.dashboard?.kpis?.pendingReplenishCount || 0);

        const applyBadge = (tabId, count, warn = false) => {
            const el = document.getElementById(`tabBadge_${tabId}`);
            if (!el) return;
            if (count > 0) {
                el.hidden = false;
                el.textContent = String(count);
                el.className = `tab-badge${warn ? ' warn' : ''}`;
            } else {
                el.hidden = true;
                el.textContent = '';
            }
        };

        applyBadge('izdaja', cartQty, false);
        applyBadge('inventura', auditCount, false);
        applyBadge('police', repPending, repPending > 0);
    }

    function updateTopBarMeta() {
        const el = document.getElementById('syncMetaPill');
        if (el) {
            const meta = state.syncMeta;
            if (state.syncDirtyNotice) {
                el.className = 'pill warn';
                el.textContent = `Nova verzija v${meta?.dbVersion || '?'} – osveži`;
            } else {
                el.className = 'pill ok';
                el.innerHTML = `<span class="live-dot"></span> ${meta ? `Strežnik v${esc(meta.dbVersion)} · ${esc(meta.hashHex)}` : 'Povezan'}`;
            }
        }
        updateTabBadges();
    }

    // --- SETUP & LOGIN ---
    function renderSetupView() {
        appRoot.innerHTML = `
            <div class="auth-wrap">
                <form class="auth-card" id="setupForm">
                    <div class="auth-head">
                        <div class="brand-badge">S</div>
                        <div>
                            <h1>Prva nastavitev skrbnika</h1>
                            <p class="auth-sub">Strežnik še nima uporabnikov. Ustvari glavni skrbniški račun.</p>
                        </div>
                    </div>
                    <div id="setupErr" class="error-box" hidden></div>
                    <div class="field">
                        <label for="setupUser">Uporabniško ime</label>
                        <input id="setupUser" type="text" value="admin" required minlength="3" maxlength="32">
                    </div>
                    <div class="field">
                        <label for="setupDisplay">Ime in priimek</label>
                        <input id="setupDisplay" type="text" value="Skrbnik skladišča" required>
                    </div>
                    <div class="field">
                        <label for="setupPass">Geslo (najmanj 8 znakov)</label>
                        <input id="setupPass" type="password" required minlength="8" autocomplete="new-password">
                    </div>
                    <div class="field">
                        <label for="setupPass2">Ponovi geslo</label>
                        <input id="setupPass2" type="password" required minlength="8" autocomplete="new-password">
                    </div>
                    <button class="btn btn-primary" style="width:100%;" type="submit">Ustvari skrbnika in vstopi</button>
                </form>
            </div>
        `;
        document.getElementById('setupForm').addEventListener('submit', async (e) => {
            e.preventDefault();
            const errEl = document.getElementById('setupErr');
            errEl.hidden = true;
            const username = document.getElementById('setupUser').value.trim();
            const displayName = document.getElementById('setupDisplay').value.trim();
            const password = document.getElementById('setupPass').value;
            const pass2 = document.getElementById('setupPass2').value;
            if (password !== pass2) {
                errEl.textContent = 'Gesli se ne ujemata.';
                errEl.hidden = false;
                return;
            }
            try {
                const res = await api('setup', { method: 'POST', body: { username, displayName, password } });
                state.needsSetup = false;
                state.user = res.user;
                state.csrfToken = res.csrfToken || '';
                await Promise.all([loadInventory(), loadDashboard()]);
                startBackgroundPolling();
                showToast('Skrbniški račun ustvarjen.');
                render();
            } catch (err) {
                errEl.textContent = err.message;
                errEl.hidden = false;
            }
        });
    }

    function renderLoginView() {
        appRoot.innerHTML = `
            <div class="auth-wrap">
                <form class="auth-card" id="loginForm">
                    <div class="auth-head">
                        <div class="brand-badge">S</div>
                        <div>
                            <h1>Skladišče Portal</h1>
                            <p class="auth-sub">Prijava za spletno izdajo, inventuro in upravljanje zalog</p>
                        </div>
                    </div>
                    <div id="loginErr" class="error-box" hidden></div>
                    <div class="field">
                        <label for="loginUser">Uporabniško ime</label>
                        <input id="loginUser" type="text" required autocomplete="username">
                    </div>
                    <div class="field">
                        <label for="loginPass">Geslo</label>
                        <input id="loginPass" type="password" required autocomplete="current-password">
                    </div>
                    <button class="btn btn-primary" style="width:100%;" type="submit">Prijava</button>
                    <p class="muted" style="margin:14px 0 0;text-align:center;">
                        Za dostop se obrni na administratorja skladišča.
                    </p>
                </form>
            </div>
        `;
        document.getElementById('loginForm').addEventListener('submit', async (e) => {
            e.preventDefault();
            const errEl = document.getElementById('loginErr');
            errEl.hidden = true;
            const username = document.getElementById('loginUser').value.trim();
            const password = document.getElementById('loginPass').value;
            try {
                const res = await api('login', { method: 'POST', body: { username, password, mode: 'session' } });
                state.user = res.user;
                state.csrfToken = res.csrfToken || '';
                state.syncMeta = res.syncMeta || null;
                state.activeTab = getTabFromHash();
                await Promise.all([loadInventory(), loadDashboard()]);
                startBackgroundPolling();
                showToast(`Dobrodošel, ${state.user.displayName}!`);
                render();
            } catch (err) {
                errEl.textContent = err.message;
                errEl.hidden = false;
            }
        });
    }

    // --- TAB 1: PREGLED (DASHBOARD) ---
    function renderPregledTab(container) {
        const d = state.dashboard;
        const k = (d && d.kpis) || {
            articlesCount: state.items.length,
            completeSetsTotal: state.items.reduce((a, i) => a + (i.completeSets || 0), 0),
            lowStockCount: state.items.filter((i) => i.isLowStock).length,
            incompleteCount: state.items.filter((i) => i.hasIncomplete).length,
            scatteredCount: 0,
            barcodesCount: 0,
            pendingReplenishCount: 0,
            mixedBoxesCount: 0,
        };
        const emptyOnboarding = k.articlesCount === 0 ? `
            <div class="empty-hero">
                <h2 style="margin:0 0 6px;">Skladišče je še prazno</h2>
                <p class="muted" style="margin:0 0 14px;">Sinhroniziraj zalogo iz Android aplikacije ali začni neposredno v spletnem portalu.</p>
                <div class="row-gap" style="justify-content:center;">
                    <button type="button" class="btn btn-primary" id="btnDashAddArticle">+ Dodaj prvi artikel</button>
                </div>
            </div>
        ` : '';

        container.innerHTML = `
            ${emptyOnboarding}
            <div class="kpi-grid">
                <div class="kpi-tile clickable" data-jump="zaloga-all">
                    <div class="kpi-val">${k.articlesCount}</div>
                    <div class="kpi-lbl">Artikli v katalogu</div>
                </div>
                <div class="kpi-tile clickable" data-jump="izdaja">
                    <div class="kpi-val" style="color:var(--success)">${k.completeSetsTotal}</div>
                    <div class="kpi-lbl">Popolni kompleti za izdajo</div>
                </div>
                <div class="kpi-tile clickable" data-jump="zaloga-low">
                    <div class="kpi-val" style="color:var(--danger)">${k.lowStockCount}</div>
                    <div class="kpi-lbl">Nizka zaloga</div>
                </div>
                <div class="kpi-tile clickable" data-jump="zaloga-incomplete">
                    <div class="kpi-val" style="color:var(--warning)">${k.incompleteCount}</div>
                    <div class="kpi-lbl">Nepopolni kompleti</div>
                </div>
                <div class="kpi-tile clickable" data-jump="barcodes">
                    <div class="kpi-val" style="color:var(--primary)">${k.barcodesCount}</div>
                    <div class="kpi-lbl">Povezane črtne kode</div>
                </div>
                <div class="kpi-tile clickable" data-jump="police">
                    <div class="kpi-val">${k.pendingReplenishCount}</div>
                    <div class="kpi-lbl">Dopolnitve polic (${k.mixedBoxesCount} mešanih)</div>
                </div>
            </div>

            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">Hitre akcije</h2>
                    <button type="button" class="btn btn-sm" id="btnDashReload">Osveži pregled</button>
                </div>
                <div class="row-gap">
                    <button type="button" class="btn btn-primary" data-jump="izdaja">📦 Nova izdaja blaga</button>
                    <button type="button" class="btn" id="btnDashScanLookup">📷 Skeniraj črtno kodo</button>
                    <button type="button" class="btn" id="btnDashScanReceipt">🧾 Skeniraj račun</button>
                    <button type="button" class="btn" data-jump="zemljevid">🗺️ Zemljevid regalov</button>
                    <button type="button" class="btn" data-jump="inventura">📋 Nadaljuj inventuro</button>
                    <button type="button" class="btn" id="btnDashNewArt">+ Nov artikel</button>
                    <button type="button" class="btn" id="btnDashBarcodes">🔗 Poveži črtne kode</button>
                    <button type="button" class="btn" id="btnDashQrLabels">🏷️ QR nalepke (6×6 cm)</button>
                </div>
            </div>

            <div class="grid-2">
                <div class="card">
                    <div class="card-head">
                        <h2 class="card-title">Pozor: Nepopolni in nizke zaloge</h2>
                    </div>
                    ${(!(d?.incompleteItems?.length) && !(d?.lowStockItems?.length))
                        ? '<p class="muted">Vse zaloge so kompletne in nad minimalno količino.</p>'
                        : `
                            <div class="table-wrap">
                                <table>
                                    <thead><tr><th>SKU / Artikel</th><th>Status</th><th>Akcija</th></tr></thead>
                                    <tbody>
                                        ${(d?.incompleteItems || []).slice(0, 6).map((it) => `
                                            <tr>
                                                <td><span class="sku-code">${esc(it.sku)}</span><br>${esc(it.name)}</td>
                                                <td><span class="pill warn">Nepopoln (${it.completeSets} polnih)</span></td>
                                                <td><button type="button" class="btn btn-sm" data-open-sku="${esc(it.sku)}">Odpri</button></td>
                                            </tr>
                                        `).join('')}
                                        ${(d?.lowStockItems || []).slice(0, 6).map((it) => `
                                            <tr>
                                                <td><span class="sku-code">${esc(it.sku)}</span><br>${esc(it.name)}</td>
                                                <td><span class="pill danger">Nizka (${it.completeSets}/${it.minQuantity})</span></td>
                                                <td><button type="button" class="btn btn-sm" data-req-rep="${esc(it.sku)}">Dopolni</button></td>
                                            </tr>
                                        `).join('')}
                                    </tbody>
                                </table>
                            </div>
                        `}
                </div>

                <div class="card">
                    <div class="card-head">
                        <h2 class="card-title">Razpršeni artikli na več policah (${d?.scatteredItems?.length || 0})</h2>
                    </div>
                    ${!(d?.scatteredItems?.length)
                        ? '<p class="muted">Noben artikel ni razpršen po več lokacijah.</p>'
                        : `
                            <div class="table-wrap">
                                <table>
                                    <thead><tr><th>SKU / Artikel</th><th>Police</th><th>Akcija</th></tr></thead>
                                    <tbody>
                                        ${d.scatteredItems.slice(0, 8).map((s) => `
                                            <tr>
                                                <td><span class="sku-code">${esc(s.sku)}</span><br>${esc(s.name)}</td>
                                                <td class="muted">${s.distinctShelves.map(esc).join(', ')}</td>
                                                <td><button type="button" class="btn btn-sm" data-open-sku="${esc(s.sku)}">Združi</button></td>
                                            </tr>
                                        `).join('')}
                                    </tbody>
                                </table>
                            </div>
                        `}
                </div>
            </div>

            <div class="grid-2">
                <div class="card">
                    <div class="card-head">
                        <h2 class="card-title">Zadnji premiki v skladišču</h2>
                        <button type="button" class="btn btn-sm" data-jump="premiki">Vsi premiki →</button>
                    </div>
                    ${!(d?.recentLogs?.length)
                        ? '<p class="muted">Še ni zabeleženih premikov.</p>'
                        : `
                            <div class="table-wrap">
                                <table>
                                    <thead><tr><th>Čas</th><th>Artikel</th><th>Količina</th><th>Uporabnik</th></tr></thead>
                                    <tbody>
                                        ${d.recentLogs.slice(0, 8).map((l) => {
                                            const sign = l.changeAmount > 0 ? `+${l.changeAmount}` : String(l.changeAmount);
                                            const cls = l.changeType === 'out' ? 'danger' : (l.changeType === 'adjust' ? 'warn' : 'ok');
                                            return `
                                                <tr>
                                                    <td class="muted">${esc(fmtDateTime(l.timestamp))}</td>
                                                    <td><span class="sku-code">${esc(l.sku)}</span> ${esc(l.itemName)}</td>
                                                    <td><span class="pill ${cls}">${esc(sign)} → ${l.resultingQty}</span></td>
                                                    <td class="muted">${esc(l.userName || l.deviceId || '—')}</td>
                                                </tr>
                                            `;
                                        }).join('')}
                                    </tbody>
                                </table>
                            </div>
                        `}
                </div>

                <div class="card">
                    <div class="card-head">
                        <h2 class="card-title">Povezane mobilne naprave</h2>
                    </div>
                    ${!(d?.recentDevices?.length)
                        ? '<p class="muted">Nobena naprava Android se še ni povezala s tem strežnikom.</p>'
                        : `
                            <div class="table-wrap">
                                <table>
                                    <thead><tr><th>Naprava</th><th>Uporabnik</th><th>Zadnji stik</th></tr></thead>
                                    <tbody>
                                        ${d.recentDevices.map((dev) => `
                                            <tr>
                                                <td><strong>${esc(dev.deviceName || dev.deviceId || 'Android')}</strong></td>
                                                <td class="muted">${esc(dev.displayName || dev.username)}</td>
                                                <td class="muted">${esc(fmtDateTime(dev.lastUsedAt))}</td>
                                            </tr>
                                        `).join('')}
                                    </tbody>
                                </table>
                            </div>
                        `}
                </div>
            </div>
        `;

        container.querySelectorAll('[data-jump]').forEach((el) => {
            el.addEventListener('click', () => {
                const target = el.dataset.jump;
                if (target === 'zaloga-all') { state.invChipFilter = 'all'; state.invWhFilter = 'all'; switchTab('zaloga'); }
                else if (target === 'zaloga-low') { state.invChipFilter = 'low'; state.invWhFilter = 'all'; switchTab('zaloga'); }
                else if (target === 'zaloga-incomplete') { state.invChipFilter = 'incomplete'; state.invWhFilter = 'all'; switchTab('zaloga'); }
                else if (target === 'barcodes') { openBarcodeManagerModal(); }
                else switchTab(target);
            });
        });

        container.querySelectorAll('[data-open-sku]').forEach((btn) => {
            btn.addEventListener('click', () => openArticleDetailModal(btn.dataset.openSku));
        });

        container.querySelectorAll('[data-req-rep]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                try {
                    await api('replenishment_add', { method: 'POST', body: { sku: btn.dataset.reqRep, neededQty: 1 } });
                    showToast(`Artikel ${btn.dataset.reqRep} dodan na seznam za dopolnitev.`);
                } catch (err) {
                    showToast(err.message, 'err');
                }
            });
        });

        document.getElementById('btnDashReload')?.addEventListener('click', async () => {
            await Promise.all([loadInventory(), loadDashboard()]);
            updateTopBarMeta();
            renderTabContent();
            showToast('Pregled osvežen.');
        });
        document.getElementById('btnDashNewArt')?.addEventListener('click', () => openArticleEditModal(null));
        document.getElementById('btnDashAddArticle')?.addEventListener('click', () => openArticleEditModal(null));
        document.getElementById('btnDashBarcodes')?.addEventListener('click', () => openBarcodeManagerModal());
        document.getElementById('btnDashQrLabels')?.addEventListener('click', () => {
            state.policeSubTab = 'qrlabels';
            switchTab('police');
        });
        document.getElementById('btnDashScanLookup')?.addEventListener('click', () => {
            openCameraScanner({
                title: 'Skeniraj kodo za vpogled v artikel',
                continuous: false,
                onSwitchToReceipt: openReceiptScannerForDispatch,
                onDetected: (code) => {
                    const shelfQr = extractShelfQrCode(code);
                    if (shelfQr) {
                        state.invQuery = shelfQr;
                        state.invChipFilter = 'all';
                        state.invWhFilter = 'all';
                        showToast(`Izbran regal: ${shelfQr}`);
                        switchTab('zaloga');
                        return;
                    }
                    const hit = findItemByCodeOrQuery(code);
                    if (hit) {
                        openArticleDetailModal(hit.item.sku);
                    } else {
                        openPairUnknownBarcodeModal(code);
                    }
                },
            });
        });
        document.getElementById('btnDashScanReceipt')?.addEventListener('click', openReceiptScannerForDispatch);
    }

    // --- TAB 2: IZDAJA BLAGA ---
    function computePickPlan(it, qty) {
        const picks = [];
        for (let b = 1; b <= (it.boxTotal || 1); b++) {
            const boxObj = (it.breakdown || []).find((x) => x.boxNum === b);
            const locs = [...((boxObj && boxObj.locations) || [])].sort((a, c) => (c.isPrimary ? 1 : 0) - (a.isPrimary ? 1 : 0) || c.count - a.count);
            let rem = qty;
            for (const l of locs) {
                if (rem <= 0 || l.count <= 0) continue;
                const take = Math.min(l.count, rem);
                rem -= take;
                picks.push({ boxNum: b, boxTotal: it.boxTotal || 1, shelf: l.name, take });
            }
        }
        return picks;
    }

    function addToDispatchCart(sku, mode, locObj = null) {
        const it = state.items.find((i) => i.sku === sku);
        if (!it) return;
        const uid = mode === 'complete_set' ? `${sku}__SET` : `${sku}__${locObj.stockId}`;
        const maxQty = mode === 'complete_set' ? it.completeSets : locObj.count;
        if (maxQty <= 0) {
            showToast(`Za "${it.name}" trenutno ni dovolj zaloge na voljo.`, 'err');
            return;
        }
        const existing = state.dispatchCart.find((c) => c.uid === uid);
        if (existing) {
            if (existing.qty < maxQty) {
                existing.qty += 1;
                showToast(`+1 ${it.name} v košarici (${existing.qty}/${maxQty})`);
            } else {
                showToast(`Dosežena največja razpoložljiva zaloga (${maxQty}).`, 'err');
                return;
            }
        } else {
            state.dispatchCart.push({
                uid,
                sku: it.sku,
                name: it.name,
                boxTotal: it.boxTotal,
                mode,
                stockId: locObj ? locObj.stockId : null,
                boxNum: locObj ? locObj.boxNum : 1,
                shelf: locObj ? locObj.shelf : it.primaryShelf,
                maxQty,
                qty: 1,
            });
            showToast(`Dodano v izdajo: ${it.name}`);
        }
        renderDispatchCartOnly();
    }

    function renderDispatchResultsOnly() {
        const box = document.getElementById('dispatchResultsBox');
        if (!box) return;
        const q = state.dispatchQuery.trim().toLowerCase();
        const matches = (q
            ? state.items.filter((it) => itemMatchesQuery(it, q))
            : state.items
        ).slice(0, 40);

        if (matches.length === 0) {
            box.innerHTML = `<p class="muted">Ni najdenih artiklov za "${esc(state.dispatchQuery)}".</p>`;
            return;
        }

        box.innerHTML = matches.map((it) => {
            const locs = collectLocationsForItem(it).filter((l) => l.count > 0);
            const bcTags = (it.barcodes || []).slice(0, 2).map((b) => `<span class="barcode-pill">${esc(b.barcode)}</span>`).join(' ');
            const locBtns = it.boxTotal > 1 || locs.length > 1
                ? `<div class="row-gap" style="margin-top:8px;">
                    ${locs.map((l) => `
                        <button type="button" class="btn btn-sm" data-act="add-loc" data-sku="${esc(it.sku)}" data-stock="${esc(l.stockId)}">
                            + Šk.${l.boxNum}/${it.boxTotal} · ${esc(l.shelf)} (${l.count})
                        </button>
                    `).join('')}
                   </div>`
                : '';
            return `
                <div class="cart-item">
                    <div class="row-gap" style="justify-content:space-between;">
                        <div>
                            <span class="sku-code">${esc(it.sku)}</span>
                            <strong>${esc(it.name)}</strong>
                            ${bcTags}
                            <div class="muted">
                                Kompletov na voljo: <strong style="color:${it.completeSets > 0 ? 'var(--success)' : 'var(--danger)'}">${it.completeSets}</strong>
                                · Glavna polica: ${esc(it.primaryShelf || '—')}
                            </div>
                        </div>
                        <button type="button" class="btn btn-primary btn-sm" data-act="add-complete" data-sku="${esc(it.sku)}" ${it.completeSets <= 0 ? 'disabled' : ''}>
                            + Izdaj komplet
                        </button>
                    </div>
                    ${locBtns}
                </div>
            `;
        }).join('');
    }

    function renderDispatchCartOnly() {
        const wrap = document.getElementById('dispatchCartBox');
        if (!wrap) return;
        const countBadge = document.getElementById('cartBadgePill');
        if (countBadge) countBadge.textContent = `${state.dispatchCart.length} poz.`;

        const submitBtn = document.getElementById('btnSubmitDispatch');
        if (submitBtn) {
            submitBtn.disabled = state.dispatchCart.length === 0;
            submitBtn.textContent = `Potrdi in knjiži izdajo (${state.dispatchCart.length})`;
        }
        const clearBtn = document.getElementById('btnClearCart');
        if (clearBtn) clearBtn.style.display = state.dispatchCart.length > 0 ? 'inline-flex' : 'none';
        updateTabBadges();

        if (state.dispatchCart.length === 0) {
            wrap.innerHTML = `<p class="muted">Košarica za izdajo je prazna. Dodaj izdelke z leve strani ali poskeniraj črtno kodo.</p>`;
            return;
        }

        wrap.innerHTML = state.dispatchCart.map((c, idx) => {
            const it = state.items.find((i) => i.sku === c.sku);
            const planHtml = c.mode === 'complete_set' && it
                ? `<div class="pick-checklist">
                    <strong>Navodilo za prevzem s polic:</strong>
                    ${computePickPlan(it, c.qty).map((p) => `<div>☐ Škatla ${p.boxNum}/${p.boxTotal}: <strong>${esc(p.shelf)}</strong> — vzemi <strong>${p.take} kos</strong></div>`).join('')}
                   </div>`
                : `<div class="pick-checklist">☐ Lokacija: <strong>${esc(c.shelf)}</strong> (Škatla ${c.boxNum}/${c.boxTotal}) — vzemi <strong>${c.qty} kos</strong></div>`;

            return `
                <div class="cart-item">
                    <div class="row-gap" style="justify-content:space-between;align-items:flex-start;">
                        <div>
                            <span class="sku-code">${esc(c.sku)}</span> <strong>${esc(c.name)}</strong>
                            <div class="muted">${c.mode === 'complete_set' ? `Popoln komplet (${c.boxTotal} šk.)` : `Posamezna lokacija: ${esc(c.shelf)}`} · Maks: ${c.maxQty}</div>
                        </div>
                        <button type="button" class="btn btn-danger btn-sm" data-act="cart-remove" data-idx="${idx}">✕</button>
                    </div>
                    ${planHtml}
                    <div class="row-gap" style="margin-top:8px;justify-content:space-between;">
                        <span class="muted">Količina za izdajo:</span>
                        <div class="qty-ctrl">
                            <button type="button" class="btn btn-sm" data-act="cart-dec" data-idx="${idx}">−</button>
                            <input type="number" min="1" max="${c.maxQty}" value="${c.qty}" data-act="cart-qty" data-idx="${idx}">
                            <button type="button" class="btn btn-sm" data-act="cart-inc" data-idx="${idx}">+</button>
                        </div>
                    </div>
                </div>
            `;
        }).join('');
    }

    function renderIzdajaTab(container) {
        const receiptHtml = state.lastDispatchReceipt ? `
            <div class="card" style="border-color:rgba(52,211,153,0.45);">
                <div class="print-only">
                    <h1 style="margin:0 0 4px;">IZDAJNICA BLAGA ${state.lastDispatchReceipt.receiptNo ? `#${esc(state.lastDispatchReceipt.receiptNo)}` : ''}</h1>
                    <div>Datum in ura: ${esc(fmtDateTime(state.lastDispatchReceipt.at))} · Izdal: ${esc(state.lastDispatchReceipt.actor)}</div>
                </div>
                <div class="card-head">
                    <div>
                        <h3 class="card-title" style="color:var(--success);">Zadnja uspešna izdaja ${state.lastDispatchReceipt.receiptNo ? `#${esc(state.lastDispatchReceipt.receiptNo)}` : ''}</h3>
                        <p class="muted" style="margin:2px 0 0;">${esc(fmtDateTime(state.lastDispatchReceipt.at))} · ${esc(state.lastDispatchReceipt.actor)}</p>
                    </div>
                    <button type="button" class="btn btn-sm no-print" id="btnPrintDispatch">Natisni izdajnico</button>
                </div>
                <ul style="margin:8px 0 0;padding-left:18px;">
                    ${state.lastDispatchReceipt.summary.map((s) => `<li>${esc(s)}</li>`).join('')}
                </ul>
                <div class="print-only">
                    <div class="print-signatures">
                        <div class="print-sign-line">Izdal (skladišče): _____________________</div>
                        <div class="print-sign-line">Prevzel (stranka / voznik): _____________________</div>
                    </div>
                </div>
            </div>
        ` : '';

        container.innerHTML = `
            ${receiptHtml}
            <div class="grid-2">
                <div class="card no-print">
                    <div class="card-head">
                        <h2 class="card-title">Izbira artiklov za izdajo</h2>
                        <div class="row-gap">
                            <button type="button" class="btn btn-primary btn-sm" id="btnDispatchScan">📷 Črtna koda</button>
                            <button type="button" class="btn btn-sm" id="btnDispatchScanReceipt">🧾 Skeniraj račun</button>
                        </div>
                    </div>
                    <div class="field">
                        <input id="dispatchSearchInput" type="text" value="${esc(state.dispatchQuery)}" placeholder="Vpiši šifro (SKU), naziv, polico ali črtno kodo + Enter...">
                    </div>
                    <div id="dispatchResultsBox" style="max-height:560px;overflow-y:auto;"></div>
                </div>

                <div class="card no-print">
                    <div class="card-head">
                        <h2 class="card-title">Seznam za izdajo</h2>
                        <span class="pill info" id="cartBadgePill">0 poz.</span>
                    </div>
                    <div class="form-grid-2">
                        <div class="field">
                            <label for="dispReceiptInput">Št. računa / dobavnice</label>
                            <input id="dispReceiptInput" type="text" value="${esc(state.dispatchReceiptNo)}" placeholder="npr. 2026-0412">
                        </div>
                        <div class="field">
                            <label for="dispNoteInput">Opomba za stranko</label>
                            <input id="dispNoteInput" type="text" value="${esc(state.dispatchNote)}" placeholder="npr. Osebni prevzem">
                        </div>
                    </div>
                    <div id="dispatchCartBox"></div>
                    <div class="row-gap" style="margin-top:12px;">
                        <button type="button" class="btn btn-success" style="flex:1;" id="btnSubmitDispatch">Potrdi in knjiži izdajo</button>
                        <button type="button" class="btn btn-danger" id="btnClearCart" style="display:none;">Izprazni</button>
                    </div>
                </div>
            </div>
        `;

        renderDispatchResultsOnly();
        renderDispatchCartOnly();

        const sInput = document.getElementById('dispatchSearchInput');
        sInput?.addEventListener('input', () => {
            state.dispatchQuery = sInput.value;
            renderDispatchResultsOnly();
        });
        sInput?.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                const term = sInput.value.trim();
                const hit = findItemByCodeOrQuery(term);
                if (hit) {
                    addToDispatchCart(hit.item.sku, 'complete_set');
                    state.dispatchQuery = '';
                    sInput.value = '';
                    renderDispatchResultsOnly();
                } else if (term) {
                    showToast(`Koda "${term}" ni bila najdena v zalogi.`, 'err');
                }
            }
        });

        document.getElementById('btnDispatchScan')?.addEventListener('click', () => {
            openCameraScanner({
                title: 'Skeniraj črtno kodo za izdajo',
                continuous: true,
                onSwitchToReceipt: openReceiptScannerForDispatch,
                onDetected: (code) => {
                    const hit = findItemByCodeOrQuery(code);
                    if (hit) {
                        addToDispatchCart(hit.item.sku, 'complete_set');
                    } else {
                        showToast(`Neznana koda: ${code}`, 'err');
                        openPairUnknownBarcodeModal(code);
                    }
                },
            });
        });
        document.getElementById('btnDispatchScanReceipt')?.addEventListener('click', openReceiptScannerForDispatch);

        document.getElementById('dispReceiptInput')?.addEventListener('input', (e) => { state.dispatchReceiptNo = e.target.value; });
        document.getElementById('dispNoteInput')?.addEventListener('input', (e) => { state.dispatchNote = e.target.value; });
        document.getElementById('btnPrintDispatch')?.addEventListener('click', () => window.print());
        document.getElementById('btnClearCart')?.addEventListener('click', () => {
            state.dispatchCart = [];
            renderDispatchCartOnly();
        });

        document.getElementById('dispatchResultsBox')?.addEventListener('click', (e) => {
            const btn = e.target.closest('button[data-act]');
            if (!btn) return;
            if (btn.dataset.act === 'add-complete') addToDispatchCart(btn.dataset.sku, 'complete_set');
            if (btn.dataset.act === 'add-loc') {
                const it = state.items.find((i) => i.sku === btn.dataset.sku);
                const loc = it ? collectLocationsForItem(it).find((l) => l.stockId === btn.dataset.stock) : null;
                if (it && loc) addToDispatchCart(it.sku, 'location', loc);
            }
        });

        const cartBox = document.getElementById('dispatchCartBox');
        cartBox?.addEventListener('click', (e) => {
            const btn = e.target.closest('button[data-act]');
            if (!btn) return;
            const idx = Number(btn.dataset.idx);
            const c = state.dispatchCart[idx];
            if (!c) return;
            if (btn.dataset.act === 'cart-remove') state.dispatchCart.splice(idx, 1);
            if (btn.dataset.act === 'cart-dec' && c.qty > 1) c.qty--;
            if (btn.dataset.act === 'cart-inc' && c.qty < c.maxQty) c.qty++;
            renderDispatchCartOnly();
        });
        cartBox?.addEventListener('change', (e) => {
            const inp = e.target.closest('input[data-act="cart-qty"]');
            if (!inp) return;
            const c = state.dispatchCart[Number(inp.dataset.idx)];
            if (!c) return;
            c.qty = Math.max(1, Math.min(c.maxQty, parseInt(inp.value, 10) || 1));
            renderDispatchCartOnly();
        });

        document.getElementById('btnSubmitDispatch')?.addEventListener('click', async () => {
            if (state.dispatchCart.length === 0) return;
            const btn = document.getElementById('btnSubmitDispatch');
            btn.disabled = true;
            try {
                const payload = {
                    receiptNo: state.dispatchReceiptNo.trim(),
                    note: state.dispatchNote.trim(),
                    items: state.dispatchCart.map((c) => ({
                        sku: c.sku,
                        qty: c.qty,
                        mode: c.mode,
                        stockId: c.stockId,
                        boxNum: c.boxNum,
                        shelf: c.shelf,
                    })),
                };
                const res = await api('dispatch', { method: 'POST', body: payload });
                state.items = res.items || state.items;
                if (res.syncMeta) state.syncMeta = res.syncMeta;
                buildAuditRowsFromInventory();
                state.lastDispatchReceipt = {
                    receiptNo: payload.receiptNo,
                    note: payload.note,
                    summary: res.summary || [],
                    at: res.syncMeta?.serverTime || new Date().toISOString(),
                    actor: state.user?.displayName || state.user?.username,
                };
                state.dispatchCart = [];
                state.dispatchReceiptNo = '';
                state.dispatchNote = '';
                updateTopBarMeta();
                showToast(`Izdaja uspešno knjižena (${res.dispatchedCount} postavk).`);
                renderTabContent();
            } catch (err) {
                btn.disabled = false;
                showToast(err.message, 'err');
            }
        });
    }

    // --- TAB 3: INVENTURA ---
    function getFilteredAuditRows() {
        const q = state.auditSearch.trim().toLowerCase();
        return Object.values(state.auditMap)
            .filter((r) => {
                if (state.auditWhFilter !== 'all' && r.warehouse !== state.auditWhFilter) return false;
                if (state.auditShelfFilter !== 'all' && r.shelf.toLowerCase() !== state.auditShelfFilter.toLowerCase()) return false;
                if (state.auditStatusFilter === 'diff' && (!r.isCounted || r.countedCount === r.bookCount)) return false;
                if (state.auditStatusFilter === 'uncounted' && r.isCounted) return false;
                if (q) {
                    const hitBc = (r.barcodes || []).some((b) => String(b.barcode).toLowerCase().includes(q));
                    if (!r.sku.toLowerCase().includes(q) && !r.name.toLowerCase().includes(q) && !r.shelf.toLowerCase().includes(q) && !hitBc) {
                        return false;
                    }
                }
                return true;
            })
            .sort((a, b) => a.shelf.localeCompare(b.shelf) || a.sku.localeCompare(b.sku) || a.boxNum - b.boxNum);
    }

    function getAuditShelfSummaries() {
        const map = {};
        for (const r of Object.values(state.auditMap)) {
            if (state.auditWhFilter !== 'all' && r.warehouse !== state.auditWhFilter) continue;
            const sh = r.shelf || 'Brez lokacije';
            if (!map[sh]) {
                map[sh] = {
                    shelf: sh,
                    total: 0,
                    counted: 0,
                    diffs: 0,
                    completed: state.auditCompletedShelves.some((s) => s.toLowerCase() === sh.toLowerCase()),
                };
            }
            map[sh].total++;
            if (r.isCounted) {
                map[sh].counted++;
                if (r.countedCount !== r.bookCount) map[sh].diffs++;
            }
        }
        if (state.auditShelfFilter !== 'all' && !map[state.auditShelfFilter]) {
            map[state.auditShelfFilter] = {
                shelf: state.auditShelfFilter,
                total: 0,
                counted: 0,
                diffs: 0,
                completed: state.auditCompletedShelves.some((s) => s.toLowerCase() === state.auditShelfFilter.toLowerCase()),
            };
        }
        return Object.values(map).sort((a, b) => a.shelf.localeCompare(b.shelf));
    }

    function refreshAuditHeaderMetrics() {
        const all = Object.values(state.auditMap);
        const countedCount = all.filter((r) => r.isCounted).length;
        const diffRows = all.filter((r) => r.isCounted && r.countedCount !== r.bookCount);
        const pct = all.length > 0 ? Math.round((countedCount / all.length) * 100) : 0;
        const summaries = getAuditShelfSummaries();
        const doneShelves = summaries.filter((s) => s.completed).length;

        const lbl = document.getElementById('auditProgressLabel');
        if (lbl) {
            lbl.textContent = `Prešteto ${countedCount} / ${all.length} pozicij (${pct}%) · Zaključene police: ${doneShelves}/${summaries.length} · Neskladja: ${diffRows.length}`;
        }
        const fill = document.getElementById('auditProgressFill');
        if (fill) fill.style.width = `${pct}%`;

        const undoBtn = document.getElementById('btnAuditUndo');
        if (undoBtn) undoBtn.disabled = state.auditUndoStack.length === 0;

        const applyBtn = document.getElementById('btnApplyAudit');
        if (applyBtn) {
            applyBtn.disabled = diffRows.length === 0;
            applyBtn.textContent = `Preglej in uskladi (${diffRows.length} sprememb)`;
        }

        const banner = document.getElementById('auditShelfActionBanner');
        if (banner) {
            if (state.auditShelfFilter === 'all') {
                banner.innerHTML = '';
            } else {
                const sh = state.auditShelfFilter;
                const shRows = Object.values(state.auditMap).filter((r) => r.shelf.toLowerCase() === sh.toLowerCase());
                const uncounted = shRows.filter((r) => !r.isCounted).length;
                const isDone = state.auditCompletedShelves.some((s) => s.toLowerCase() === sh.toLowerCase());
                banner.innerHTML = `
                    <div class="row-gap no-print" style="margin-bottom:12px;padding:10px 12px;border-radius:10px;border:1px solid ${isDone ? 'rgba(52,211,153,0.45)' : 'var(--border-bright)'};background:${isDone ? 'var(--success-bg)' : 'var(--bg-primary)'};justify-content:space-between;">
                        <div>
                            <strong>${isDone ? `✅ Polica ${esc(sh)} zaključena` : `🔄 Aktivna polica: ${esc(sh)}`}</strong>
                            <span class="muted" style="margin-left:8px;">${uncounted === 0 ? 'Vse pozicije na polici so preštete.' : `Še ${uncounted} nepreštetih pozicij.`}</span>
                        </div>
                        <button type="button" class="btn btn-sm ${isDone ? '' : 'btn-success'}" id="btnToggleFinishShelf">${isDone ? 'Ponovno odpri polico' : `✓ Zaključi polico ${esc(sh)}`}</button>
                    </div>
                `;
                document.getElementById('btnToggleFinishShelf')?.addEventListener('click', () => {
                    if (isDone) {
                        state.auditCompletedShelves = state.auditCompletedShelves.filter((s) => s.toLowerCase() !== sh.toLowerCase());
                        saveAuditDraft();
                        refreshAuditHeaderMetrics();
                        renderAuditShelfSelectOptions();
                    } else {
                        openAuditFinishShelfModal(sh);
                    }
                });
            }
        }
    }

    function renderAuditShelfSelectOptions() {
        const sel = document.getElementById('auditShelfSelect');
        if (!sel) return;
        const summaries = getAuditShelfSummaries();
        sel.innerHTML = `<option value="all">Vse police (${summaries.length})</option>` +
            summaries.map((sc) => {
                const ic = sc.completed ? '✅' : (sc.counted > 0 ? '🔄' : '⬜');
                return `<option value="${esc(sc.shelf)}" ${state.auditShelfFilter === sc.shelf ? 'selected' : ''}>${ic} ${esc(sc.shelf)} (${sc.counted}/${sc.total})</option>`;
            }).join('');
    }

    function openAuditFinishShelfModal(shelf) {
        const uncounted = Object.values(state.auditMap).filter(
            (r) => !r.isCounted && r.shelf.toLowerCase() === shelf.toLowerCase()
        );
        if (uncounted.length === 0) {
            if (!state.auditCompletedShelves.some((s) => s.toLowerCase() === shelf.toLowerCase())) {
                state.auditCompletedShelves.push(shelf);
            }
            saveAuditDraft();
            showToast(`✅ Polica ${shelf} zaključena.`);
            refreshAuditHeaderMetrics();
            renderAuditShelfSelectOptions();
            return;
        }
        openModal({
            title: `Zaključi polico ${shelf}?`,
            subtitle: `${uncounted.length} pozicij na tej polici še ni bilo preštetih.`,
            bodyHtml: `
                <div style="max-height:180px;overflow-y:auto;margin-bottom:12px;">
                    ${uncounted.slice(0, 10).map((u) => `<div class="muted" style="margin-bottom:4px;">• ${esc(u.name)} (Šk.${u.boxNum}/${u.boxTotal}) · sistem: <strong>${u.bookCount}</strong></div>`).join('')}
                    ${uncounted.length > 10 ? `<div class="muted">… in še ${uncounted.length - 10}</div>` : ''}
                </div>
                <div style="display:flex;flex-direction:column;gap:8px;">
                    <button type="button" class="btn btn-danger" id="btnFinishShelfZero">Označi manjkajoče kot 0 kos (manjka)</button>
                    <button type="button" class="btn btn-success" id="btnFinishShelfOk">Potrdi knjižno stanje (vse je na polici)</button>
                </div>
            `,
            footHtml: `<button type="button" class="btn" id="btnFinishShelfBack">Vrni se na štetje</button>`,
            small: true,
            onMount: () => {
                document.getElementById('btnFinishShelfBack')?.addEventListener('click', closeModal);
                const finishWith = (asZero) => {
                    for (const u of uncounted) {
                        u.countedCount = asZero ? 0 : u.bookCount;
                        u.isCounted = true;
                    }
                    if (!state.auditCompletedShelves.some((s) => s.toLowerCase() === shelf.toLowerCase())) {
                        state.auditCompletedShelves.push(shelf);
                    }
                    saveAuditDraft();
                    closeModal();
                    showToast(`✅ Polica ${shelf} zaključena.`);
                    renderTabContent();
                };
                document.getElementById('btnFinishShelfZero')?.addEventListener('click', () => finishWith(true));
                document.getElementById('btnFinishShelfOk')?.addEventListener('click', () => finishWith(false));
            },
        });
    }

    function updateAuditDiffCell(stockId) {
        const r = state.auditMap[stockId];
        if (!r) return;
        const diffEl = document.getElementById(`diff_${stockId}`);
        if (diffEl) {
            const diff = r.countedCount - r.bookCount;
            const cls = diff === 0 ? 'ok' : (diff > 0 ? 'info' : 'danger');
            const label = r.isCounted ? (diff === 0 ? 'OK' : (diff > 0 ? `+${diff}` : String(diff))) : 'Neprešteto';
            diffEl.innerHTML = `<span class="pill ${r.isCounted ? cls : ''}">${label}</span>`;
        }
        const inp = document.querySelector(`input[data-act="audit-input"][data-id="${CSS.escape(stockId)}"]`);
        if (inp && Number(inp.value) !== r.countedCount) inp.value = String(r.countedCount);
        saveAuditDraft();
        refreshAuditHeaderMetrics();
    }

    function renderAuditTableRowsOnly() {
        const tbody = document.getElementById('auditTableBody');
        if (!tbody) return;
        const filtered = getFilteredAuditRows();
        if (filtered.length === 0) {
            tbody.innerHTML = `<tr><td colspan="6" class="muted">Ni vrstic za trenutni filter.</td></tr>`;
            refreshAuditHeaderMetrics();
            return;
        }
        tbody.innerHTML = filtered.map((r) => {
            const diff = r.countedCount - r.bookCount;
            const pillCls = r.isCounted ? (diff === 0 ? 'ok' : (diff > 0 ? 'info' : 'danger')) : '';
            const pillTxt = r.isCounted ? (diff === 0 ? 'OK' : (diff > 0 ? `+${diff}` : String(diff))) : 'Neprešteto';
            return `
                <tr>
                    <td>
                        <div class="sku-code">${esc(r.sku)} ${r.isUnexpected ? '<span class="pill warn">VIŠEK</span>' : ''}</div>
                        <div>${esc(r.name)}</div>
                        <div class="muted">Škatla ${r.boxNum}/${r.boxTotal}</div>
                    </td>
                    <td>
                        <div><strong>${esc(r.shelf)}</strong></div>
                        <div class="muted">${esc(warehouseLabel(r.warehouse))}</div>
                    </td>
                    <td><strong>${r.bookCount}</strong></td>
                    <td>
                        <div class="qty-ctrl">
                            <button type="button" class="btn btn-sm no-print" data-act="audit-dec" data-id="${esc(r.stockId)}">−</button>
                            <input type="number" min="0" value="${r.countedCount}" data-act="audit-input" data-id="${esc(r.stockId)}">
                            <button type="button" class="btn btn-sm no-print" data-act="audit-inc" data-id="${esc(r.stockId)}">+</button>
                            ${r.isUnexpected ? '' : `<button type="button" class="btn btn-sm no-print" title="Označi kot OK" data-act="audit-match" data-id="${esc(r.stockId)}">✓</button>`}
                        </div>
                    </td>
                    <td id="diff_${esc(r.stockId)}"><span class="pill ${pillCls}">${pillTxt}</span></td>
                </tr>
            `;
        }).join('');
        refreshAuditHeaderMetrics();
    }

    function exportAuditCsv(rows) {
        const lines = ['"SKU";"Artikel";"Škatla";"Polica";"Knjigovodsko";"Prešteto";"Razlika"'];
        for (const r of rows) {
            lines.push(`"${r.sku}";"${r.name.replace(/"/g, '""')}";${r.boxNum}/${r.boxTotal};"${r.shelf.replace(/"/g, '""')}";${r.bookCount};${r.countedCount};${r.countedCount - r.bookCount}`);
        }
        const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = `inventura-${new Date().toISOString().slice(0, 10)}.csv`;
        a.click();
        URL.revokeObjectURL(a.href);
    }

    function renderInventuraTab(container) {
        const summaries = getAuditShelfSummaries();

        container.innerHTML = `
            <div class="print-only">
                <h1 style="margin:0 0 4px;">INVENTURNI ZAPISNIK</h1>
                <div>Datum: ${esc(fmtDateTime(new Date().toISOString()))} · Izvedel: ${esc(state.user?.displayName || state.user?.username)}</div>
            </div>
            <div class="card">
                <div class="card-head no-print">
                    <div>
                        <h2 class="card-title">Spletna inventura in štetje zaloge</h2>
                        <div class="muted" id="auditProgressLabel">Nalaganje...</div>
                    </div>
                    <div class="row-gap">
                        <button type="button" class="btn btn-primary btn-sm" id="btnAuditScanCam">📷 Skeniraj v inventuro</button>
                        <button type="button" class="btn btn-sm" id="btnAuditUndo">↩ Razveljavi</button>
                        <button type="button" class="btn btn-sm" id="btnAuditPrint">Natisni zapisnik</button>
                        <button type="button" class="btn btn-sm" id="btnAuditCsv">Izvoz CSV</button>
                        <button type="button" class="btn btn-danger btn-sm" id="btnAuditReset">Ponastavi štetje</button>
                    </div>
                </div>
                <div class="progress-track no-print"><div class="progress-fill" id="auditProgressFill" style="width:0%"></div></div>
                <div class="row-gap no-print" style="margin-bottom:12px;">
                    <select id="auditWhSelect" style="max-width:210px;">
                        <option value="all">Vsa skladišča</option>
                        ${state.warehouses.map((w) => `<option value="${esc(w.id)}" ${state.auditWhFilter === w.id ? 'selected' : ''}>${esc(w.name)}</option>`).join('')}
                    </select>
                    <select id="auditShelfSelect" style="max-width:240px;">
                        <option value="all">Vse police (${summaries.length})</option>
                    </select>
                    <select id="auditStatusSelect" style="max-width:190px;">
                        <option value="all" ${state.auditStatusFilter === 'all' ? 'selected' : ''}>Vse vrstice</option>
                        <option value="diff" ${state.auditStatusFilter === 'diff' ? 'selected' : ''}>Samo razlike</option>
                        <option value="uncounted" ${state.auditStatusFilter === 'uncounted' ? 'selected' : ''}>Še neprešteto</option>
                    </select>
                    <input id="auditScanInput" type="text" value="${esc(state.auditSearch)}" placeholder="Išči ali skeniraj (QR regala / artikel) + Enter..." style="flex:1;min-width:210px;">
                </div>
                <div id="auditShelfActionBanner"></div>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr><th>Šifra / Artikel</th><th>Lokacija</th><th>Sistem</th><th>Prešteto</th><th>Status</th></tr>
                        </thead>
                        <tbody id="auditTableBody"></tbody>
                    </table>
                </div>
                <div class="row-gap no-print" style="margin-top:14px;justify-content:space-between;">
                    <input id="auditNoteInput" type="text" value="${esc(state.auditNote)}" placeholder="Opomba inventure (npr. Mesečni popis)" style="flex:1;min-width:220px;">
                    <button type="button" class="btn btn-success" id="btnApplyAudit">Preglej in uskladi zalogo</button>
                </div>
                <div class="print-only">
                    <div class="print-signatures">
                        <div class="print-sign-line">Popis opravil: _____________________</div>
                        <div class="print-sign-line">Odobril vodja: _____________________</div>
                    </div>
                </div>
            </div>
        `;

        renderAuditShelfSelectOptions();
        renderAuditTableRowsOnly();

        function recordUndo(entry, wasAddedUnexpected = false) {
            state.auditUndoStack.push({
                stockId: entry.stockId,
                prevCounted: !!entry.isCounted,
                prevCount: entry.countedCount,
                wasAddedUnexpected,
                label: entry.name,
            });
            if (state.auditUndoStack.length > 30) state.auditUndoStack.shift();
        }

        function incrementExistingAuditRow(match) {
            recordUndo(match, false);
            match.countedCount = (match.isCounted ? match.countedCount : 0) + 1;
            match.isCounted = true;
            saveAuditDraft();
            showToast(`+1 na ${match.sku} (${match.shelf}): zdaj ${match.countedCount}`);
            renderAuditTableRowsOnly();
            renderAuditShelfSelectOptions();
        }

        function openWrongShelfResolutionModal(item, boxNum, lockedShelf) {
            const boxBreakdown = (item.breakdown || []).find((b) => b.boxNum === boxNum);
            const otherLocs = (boxBreakdown?.locations || []).filter(
                (l) => !l.boxId && l.count > 0 && l.name.toLowerCase() !== lockedShelf.toLowerCase()
            );
            const firstRowOnShelf = Object.values(state.auditMap).find(
                (r) => r.shelf.toLowerCase() === lockedShelf.toLowerCase()
            );
            const lockedWh = firstRowOnShelf?.warehouse || item.primaryWarehouse || 'zgornje';

            openModal({
                title: `Artikel na nepričakovani polici (${lockedShelf})`,
                subtitle: `${item.name} (Šk.${boxNum}/${item.boxTotal}) ni knjižen na ${lockedShelf}.`,
                small: true,
                bodyHtml: `
                    <p class="muted" style="margin-top:0;">
                        ${otherLocs.length > 0
                            ? `Knjiženo drugje: ${otherLocs.map((l) => `${esc(l.name)} (${l.count} kos)`).join(', ')}`
                            : 'Ta škatla trenutno nima knjižene zaloge drugje.'}
                    </p>
                    <div style="display:flex;flex-direction:column;gap:8px;">
                        <button type="button" class="btn btn-primary" id="btnWrongAddSurplus">Preštej na ${esc(lockedShelf)} kot VIŠEK (+1)</button>
                        ${otherLocs.map((l, idx) => `
                            <button type="button" class="btn" data-wrong-move="${idx}" data-from-id="${esc(l.stockId || '')}" data-from-shelf="${esc(l.name)}">
                                Prestavi 1 kos: ${esc(l.name)} ➔ ${esc(lockedShelf)} (tam: ${l.count})
                            </button>
                        `).join('')}
                    </div>
                `,
                footHtml: `<button type="button" class="btn" id="btnWrongCancel">Prekliči (pomota)</button>`,
                onMount: (host) => {
                    document.getElementById('btnWrongCancel')?.addEventListener('click', closeModal);
                    document.getElementById('btnWrongAddSurplus')?.addEventListener('click', () => {
                        const sid = `${item.sku}_b${boxNum}_${lockedShelf}`;
                        const existing = state.auditMap[sid];
                        if (existing) {
                            incrementExistingAuditRow(existing);
                        } else {
                            const added = {
                                stockId: sid,
                                sku: item.sku,
                                name: item.name,
                                boxNum,
                                boxTotal: Math.max(1, item.boxTotal || 1),
                                barcodes: item.barcodes || [],
                                shelf: lockedShelf,
                                warehouse: lockedWh,
                                bookCount: 0,
                                countedCount: 0,
                                isCounted: false,
                                isUnexpected: true,
                            };
                            recordUndo(added, true);
                            added.countedCount = 1;
                            added.isCounted = true;
                            state.auditMap[sid] = added;
                            saveAuditDraft();
                            showToast(`⚠ Dodan višek ${item.sku} na ${lockedShelf} (1 kos)`);
                        }
                        closeModal();
                        renderTabContent();
                    });
                    host.querySelectorAll('button[data-wrong-move]').forEach((btn) => {
                        btn.addEventListener('click', async () => {
                            const fromStockId = btn.dataset.fromId || `${item.sku}_b${boxNum}_${btn.dataset.fromShelf}`;
                            btn.disabled = true;
                            try {
                                await api('stock_move', {
                                    method: 'POST',
                                    body: { fromStockId, toShelf: lockedShelf, qty: 1 },
                                });
                                await refreshActiveData();
                                buildAuditRowsFromInventory();
                                const targetRow = Object.values(state.auditMap).find(
                                    (r) => r.sku === item.sku && r.boxNum === boxNum && r.shelf.toLowerCase() === lockedShelf.toLowerCase()
                                );
                                if (targetRow) {
                                    targetRow.countedCount = 1;
                                    targetRow.isCounted = true;
                                }
                                saveAuditDraft();
                                closeModal();
                                showToast(`Prestavljeno na ${lockedShelf} in prešteto.`);
                                renderTabContent();
                            } catch (err) {
                                btn.disabled = false;
                                showToast(err.message, 'err');
                            }
                        });
                    });
                },
            });
        }

        function applyAuditScanHit(term) {
            const hit = findItemByCodeOrQuery(term);
            if (!hit) return false;
            const targetSku = hit.item.sku;
            const boxFilter = hit.matchedBarcode ? hit.matchedBarcode.boxNum : null;

            if (state.auditShelfFilter !== 'all') {
                const shelfRows = Object.values(state.auditMap).filter(
                    (r) => r.shelf.toLowerCase() === state.auditShelfFilter.toLowerCase() &&
                        r.sku === targetSku &&
                        (!boxFilter || r.boxNum === boxFilter)
                );
                if (shelfRows.length === 1) {
                    incrementExistingAuditRow(shelfRows[0]);
                    return true;
                }
                if (shelfRows.length > 1 && !boxFilter) {
                    openModal({
                        title: `Izberi škatlo (${hit.item.sku})`,
                        subtitle: hit.item.name,
                        small: true,
                        bodyHtml: `<div style="display:flex;flex-direction:column;gap:8px;">
                            ${shelfRows.map((sr) => `<button type="button" class="btn btn-primary" data-pick-box="${sr.boxNum}">Škatla ${sr.boxNum}/${sr.boxTotal} (sistem ${sr.bookCount})</button>`).join('')}
                        </div>`,
                        footHtml: `<button type="button" class="btn" id="btnCancelBoxPick">Prekliči</button>`,
                        onMount: (host) => {
                            document.getElementById('btnCancelBoxPick')?.addEventListener('click', closeModal);
                            host.querySelectorAll('button[data-pick-box]').forEach((b) => {
                                b.addEventListener('click', () => {
                                    const bn = Number(b.dataset.pickBox);
                                    const row = shelfRows.find((r) => r.boxNum === bn);
                                    closeModal();
                                    if (row) incrementExistingAuditRow(row);
                                });
                            });
                        },
                    });
                    return true;
                }
                openWrongShelfResolutionModal(hit.item, boxFilter || 1, state.auditShelfFilter);
                return true;
            }

            const rows = getFilteredAuditRows();
            const match = rows.find((r) => r.sku === targetSku && (!boxFilter || r.boxNum === boxFilter))
                || Object.values(state.auditMap).find((r) => r.sku === targetSku && (!boxFilter || r.boxNum === boxFilter));
            if (match) {
                incrementExistingAuditRow(match);
                return true;
            }
            return false;
        }

        activeAuditScanHandler = (code) => {
            const shelfQr = extractShelfQrCode(code);
            if (shelfQr) {
                state.auditShelfFilter = shelfQr;
                saveAuditDraft();
                showToast(`Regal inventure: ${shelfQr}`);
                renderTabContent();
                return true;
            }
            if (applyAuditScanHit(code)) {
                return true;
            }
            showToast(`Koda "${code}" ni bila najdena v inventuri.`, 'err');
            return false;
        };

        document.getElementById('auditWhSelect')?.addEventListener('change', (e) => {
            state.auditWhFilter = e.target.value;
            state.auditShelfFilter = 'all';
            renderTabContent();
        });
        document.getElementById('auditShelfSelect')?.addEventListener('change', (e) => {
            state.auditShelfFilter = e.target.value;
            saveAuditDraft();
            renderAuditTableRowsOnly();
        });
        document.getElementById('auditStatusSelect')?.addEventListener('change', (e) => {
            state.auditStatusFilter = e.target.value;
            renderAuditTableRowsOnly();
        });

        const scanInp = document.getElementById('auditScanInput');
        scanInp?.addEventListener('input', () => {
            state.auditSearch = scanInp.value;
            renderAuditTableRowsOnly();
        });

        scanInp?.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                const term = scanInp.value.trim();
                if (!term) return;
                const shelfQr = extractShelfQrCode(term);
                if (shelfQr) {
                    state.auditShelfFilter = shelfQr;
                    state.auditSearch = '';
                    scanInp.value = '';
                    saveAuditDraft();
                    showToast(`Regal inventure: ${shelfQr}`);
                    renderTabContent();
                    return;
                }
                if (applyAuditScanHit(term)) {
                    state.auditSearch = '';
                    scanInp.value = '';
                    renderAuditTableRowsOnly();
                } else {
                    showToast(`Koda "${term}" ni bila najdena v inventuri.`, 'err');
                }
            }
        });

        document.getElementById('btnAuditScanCam')?.addEventListener('click', () => {
            openCameraScanner({
                title: 'Skeniraj v inventuro (+1 kos)',
                continuous: true,
                onDetected: (code) => {
                    const shelfQr = extractShelfQrCode(code);
                    if (shelfQr) {
                        state.auditShelfFilter = shelfQr;
                        saveAuditDraft();
                        showToast(`Regal inventure: ${shelfQr}`);
                        renderTabContent();
                        return;
                    }
                    if (!applyAuditScanHit(code)) {
                        showToast(`Neznana koda: ${code}`, 'err');
                    }
                },
            });
        });

        document.getElementById('btnAuditUndo')?.addEventListener('click', () => {
            const last = state.auditUndoStack.pop();
            if (!last) return;
            if (last.wasAddedUnexpected) {
                delete state.auditMap[last.stockId];
            } else if (state.auditMap[last.stockId]) {
                state.auditMap[last.stockId].isCounted = last.prevCounted;
                state.auditMap[last.stockId].countedCount = last.prevCount;
            }
            saveAuditDraft();
            showToast(`Razveljavljeno: ${last.label}`);
            renderTabContent();
        });

        const tbody = document.getElementById('auditTableBody');
        tbody?.addEventListener('click', (e) => {
            const b = e.target.closest('button[data-act]');
            if (!b) return;
            const entry = state.auditMap[b.dataset.id];
            if (!entry) return;
            if (b.dataset.act === 'audit-dec') entry.countedCount = Math.max(0, (entry.isCounted ? entry.countedCount : entry.bookCount) - 1);
            if (b.dataset.act === 'audit-inc') entry.countedCount = (entry.isCounted ? entry.countedCount : entry.bookCount) + 1;
            if (b.dataset.act === 'audit-match') entry.countedCount = entry.bookCount;
            entry.isCounted = true;
            updateAuditDiffCell(entry.stockId);
        });
        tbody?.addEventListener('input', (e) => {
            const inp = e.target.closest('input[data-act="audit-input"]');
            if (!inp) return;
            const entry = state.auditMap[inp.dataset.id];
            if (!entry) return;
            entry.countedCount = Math.max(0, parseInt(inp.value, 10) || 0);
            entry.isCounted = true;
            updateAuditDiffCell(entry.stockId);
        });

        document.getElementById('auditNoteInput')?.addEventListener('input', (e) => {
            state.auditNote = e.target.value;
            saveAuditDraft();
        });
        document.getElementById('btnAuditPrint')?.addEventListener('click', () => window.print());
        document.getElementById('btnAuditCsv')?.addEventListener('click', () => exportAuditCsv(getFilteredAuditRows()));
        document.getElementById('btnAuditReset')?.addEventListener('click', () => {
            openConfirmModal({
                title: 'Ponastavi štetje inventure?',
                message: 'Vsa doslej prešteta števila in zaključene police v osnutku bodo izbrisana in ponastavljena na sistemsko stanje.',
                confirmLabel: 'Ponastavi',
                danger: true,
                onConfirm: () => {
                    clearAuditDraft();
                    state.auditMap = {};
                    state.auditNote = '';
                    state.auditCompletedShelves = [];
                    state.auditUndoStack = [];
                    buildAuditRowsFromInventory();
                    renderTabContent();
                    showToast('Štetje ponastavljeno.');
                },
            });
        });

        document.getElementById('btnApplyAudit')?.addEventListener('click', () => {
            const changed = Object.values(state.auditMap).filter((r) => r.isCounted && r.countedCount !== r.bookCount);
            if (changed.length === 0) return;

            const surplus = changed.filter((r) => r.countedCount > r.bookCount).reduce((s, r) => s + (r.countedCount - r.bookCount), 0);
            const shortage = changed.filter((r) => r.countedCount < r.bookCount).reduce((s, r) => s + (r.bookCount - r.countedCount), 0);
            const hasLarge = changed.some((r) => Math.abs(r.countedCount - r.bookCount) >= 5);

            openModal({
                title: 'Predogled uskladitve zaloge',
                subtitle: `${changed.length} sprememb bo zapisanih na strežnik.`,
                bodyHtml: `
                    <div class="row-gap" style="margin-bottom:10px;">
                        <span class="pill info">${changed.length} sprememb</span>
                        ${surplus > 0 ? `<span class="pill ok">+${surplus} višek</span>` : ''}
                        ${shortage > 0 ? `<span class="pill danger">−${shortage} manko</span>` : ''}
                    </div>
                    ${hasLarge ? `<div class="pill warn" style="margin-bottom:10px;">⚠ Zaznano je večje odstopanje (5+ kos). Preveri pred potrditvijo!</div>` : ''}
                    <div class="table-wrap" style="max-height:280px;overflow-y:auto;">
                        <table>
                            <thead><tr><th>Artikel</th><th>Polica</th><th>Sistem ➔ Prešteto</th><th>Razlika</th></tr></thead>
                            <tbody>
                                ${changed.map((r) => {
                                    const d = r.countedCount - r.bookCount;
                                    const sign = d > 0 ? `+${d}` : String(d);
                                    return `<tr>
                                        <td><div class="sku-code">${esc(r.sku)}</div><div>${esc(r.name)} (Šk.${r.boxNum})</div></td>
                                        <td>${esc(r.shelf)}</td>
                                        <td>${r.bookCount} ➔ <strong>${r.countedCount}</strong></td>
                                        <td><span class="pill ${d > 0 ? 'info' : 'danger'}">${sign}</span></td>
                                    </tr>`;
                                }).join('')}
                            </tbody>
                        </table>
                    </div>
                `,
                footHtml: `
                    <button type="button" class="btn" id="btnCancelAuditPreview">Prekliči</button>
                    <button type="button" class="btn btn-success" id="btnConfirmAuditPreview">Potrdi in zapiši v bazo</button>
                `,
                onMount: () => {
                    document.getElementById('btnCancelAuditPreview')?.addEventListener('click', closeModal);
                    document.getElementById('btnConfirmAuditPreview')?.addEventListener('click', async () => {
                        const confirmBtn = document.getElementById('btnConfirmAuditPreview');
                        if (confirmBtn) confirmBtn.disabled = true;
                        try {
                            const res = await api('audit_apply', {
                                method: 'POST',
                                body: {
                                    shelfFilter: state.auditShelfFilter,
                                    note: state.auditNote.trim(),
                                    entries: changed.map((r) => ({
                                        stockId: r.stockId,
                                        sku: r.sku,
                                        boxNum: r.boxNum,
                                        shelf: r.shelf,
                                        warehouse: r.warehouse,
                                        countedCount: r.countedCount,
                                    })),
                                },
                            });
                            state.items = res.items || state.items;
                            if (res.syncMeta) state.syncMeta = res.syncMeta;
                            clearAuditDraft();
                            state.auditMap = {};
                            state.auditNote = '';
                            state.auditCompletedShelves = [];
                            state.auditUndoStack = [];
                            buildAuditRowsFromInventory();
                            updateTopBarMeta();
                            closeModal();
                            showToast(`Inventura shranjena (${res.adjustedCount} usklajenih pozicij).`);
                            renderTabContent();
                        } catch (err) {
                            if (confirmBtn) confirmBtn.disabled = false;
                            showToast(err.message, 'err');
                        }
                    });
                },
            });
        });
    }

    // --- ARTICLE & BARCODE MODALS ---
    function openArticleEditModal(existingItem = null) {
        const isEdit = !!existingItem;
        const firstWh = state.warehouses[0]?.id || 'spodnje';
        openModal({
            title: isEdit ? `Uredi artikel ${existingItem.sku}` : 'Nov artikel',
            subtitle: isEdit ? existingItem.name : 'Dodaj izdelek neposredno v skladišče',
            bodyHtml: `
                <form id="artEditForm">
                    <div class="form-grid-2">
                        <div class="field">
                            <label for="aeSku">Šifra (SKU) *</label>
                            <input id="aeSku" type="text" required maxlength="64" value="${esc(existingItem?.sku || '')}" ${isEdit ? 'readonly' : ''}>
                        </div>
                        <div class="field">
                            <label for="aeCat">Kategorija</label>
                            <input id="aeCat" type="text" value="${esc(existingItem?.category || 'Pohištvo')}">
                        </div>
                    </div>
                    <div class="field">
                        <label for="aeName">Naziv artikla *</label>
                        <input id="aeName" type="text" required maxlength="190" value="${esc(existingItem?.name || '')}">
                    </div>
                    <div class="form-grid-2">
                        <div class="field">
                            <label for="aeBoxTotal">Število škatel v kompletu</label>
                            <input id="aeBoxTotal" type="number" min="1" max="99" value="${existingItem?.boxTotal || 1}">
                        </div>
                        <div class="field">
                            <label for="aeMinQty">Minimalna zaloga (opozorilo)</label>
                            <input id="aeMinQty" type="number" min="0" value="${existingItem?.minQuantity ?? 1}">
                        </div>
                    </div>
                    <div class="form-grid-2">
                        <div class="field">
                            <label for="aeUnit">Enota</label>
                            <input id="aeUnit" type="text" value="${esc(existingItem?.unit || 'kos')}">
                        </div>
                        <div class="field">
                            <label for="aeWh">Primarno skladišče</label>
                            <select id="aeWh">
                                ${state.warehouses.map((w) => `<option value="${esc(w.id)}" ${(existingItem?.primaryWarehouse || firstWh) === w.id ? 'selected' : ''}>${esc(w.name)}</option>`).join('')}
                            </select>
                        </div>
                    </div>
                    ${!isEdit ? `
                        <div class="form-grid-2">
                            <div class="field">
                                <label for="aeInitShelf">Začetna polica / regal (opcijsko)</label>
                                <input id="aeInitShelf" type="text" placeholder="npr. Regal A-01">
                            </div>
                            <div class="field">
                                <label for="aeInitCount">Začetna količina (kompleti)</label>
                                <input id="aeInitCount" type="number" min="0" value="1">
                            </div>
                        </div>
                    ` : ''}
                    <div class="field">
                        <label for="aeNotes">Opombe</label>
                        <textarea id="aeNotes" rows="2">${esc(existingItem?.notes || '')}</textarea>
                    </div>
                    <div class="row-gap" style="justify-content:flex-end;">
                        <button type="button" class="btn" id="btnCancelArtEdit">Prekliči</button>
                        <button type="submit" class="btn btn-primary">${isEdit ? 'Shrani spremembe' : 'Ustvari artikel'}</button>
                    </div>
                </form>
            `,
            onMount: () => {
                document.getElementById('btnCancelArtEdit')?.addEventListener('click', closeModal);
                document.getElementById('artEditForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const payload = {
                        sku: document.getElementById('aeSku').value.trim(),
                        name: document.getElementById('aeName').value.trim(),
                        category: document.getElementById('aeCat').value.trim(),
                        boxTotal: Math.max(1, parseInt(document.getElementById('aeBoxTotal').value, 10) || 1),
                        minQuantity: Math.max(0, parseInt(document.getElementById('aeMinQty').value, 10) || 0),
                        unit: document.getElementById('aeUnit').value.trim() || 'kos',
                        primaryWarehouse: document.getElementById('aeWh').value,
                        notes: document.getElementById('aeNotes').value.trim(),
                    };
                    if (!isEdit) {
                        const shelf = document.getElementById('aeInitShelf').value.trim();
                        if (shelf) {
                            payload.initialShelf = shelf;
                            payload.initialWarehouse = payload.primaryWarehouse;
                            payload.initialCount = Math.max(0, parseInt(document.getElementById('aeInitCount').value, 10) || 0);
                        }
                    }
                    try {
                        await api('article_save', { method: 'POST', body: payload });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast(isEdit ? 'Artikel posodobljen.' : `Artikel ${payload.sku} ustvarjen.`);
                        closeModal();
                        renderTabContent();
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });
            },
        });
    }

    function openPairUnknownBarcodeModal(barcode) {
        openModal({
            title: `Poveži črtno kodo: ${barcode}`,
            subtitle: 'Koda še ni povezana z izdelkom. Izberi artikel za parjenje.',
            small: true,
            bodyHtml: `
                <form id="pairUnknownForm">
                    <div class="field">
                        <label for="puSearch">Filtriraj artikel</label>
                        <input id="puSearch" type="text" placeholder="Vpiši SKU ali naziv...">
                    </div>
                    <div class="field">
                        <label for="puSkuSelect">Artikel</label>
                        <select id="puSkuSelect" required>
                            ${state.items.map((it) => `<option value="${esc(it.sku)}">${esc(it.sku)} — ${esc(it.name)}</option>`).join('')}
                        </select>
                    </div>
                    <div class="form-grid-2">
                        <div class="field">
                            <label for="puBoxNum">Škatla št.</label>
                            <input id="puBoxNum" type="number" min="1" value="1">
                        </div>
                        <div class="field">
                            <label for="puLabel">Opomba (opcijsko)</label>
                            <input id="puLabel" type="text" placeholder="npr. EAN-13">
                        </div>
                    </div>
                    <div class="row-gap" style="justify-content:flex-end;">
                        <button type="button" class="btn" id="btnCancelPU">Prekliči</button>
                        <button type="submit" class="btn btn-primary" ${state.items.length === 0 ? 'disabled' : ''}>Poveži kodo</button>
                    </div>
                </form>
            `,
            onMount: () => {
                document.getElementById('btnCancelPU')?.addEventListener('click', closeModal);
                document.getElementById('puSearch')?.addEventListener('input', (e) => {
                    const q = e.target.value.trim().toLowerCase();
                    const sel = document.getElementById('puSkuSelect');
                    if (!sel) return;
                    const list = q ? state.items.filter((it) => it.sku.toLowerCase().includes(q) || it.name.toLowerCase().includes(q)) : state.items;
                    sel.innerHTML = list.map((it) => `<option value="${esc(it.sku)}">${esc(it.sku)} — ${esc(it.name)}</option>`).join('');
                });
                document.getElementById('pairUnknownForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const sku = document.getElementById('puSkuSelect').value;
                    if (!sku) return;
                    try {
                        await api('barcode_pair', {
                            method: 'POST',
                            body: {
                                barcode,
                                sku,
                                boxNum: parseInt(document.getElementById('puBoxNum').value, 10) || 1,
                                label: document.getElementById('puLabel').value.trim(),
                            },
                        });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast(`Koda ${barcode} povezana s ${sku}.`);
                        closeModal();
                        renderTabContent();
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });
            },
        });
    }

    async function openBarcodeManagerModal() {
        try {
            await loadBarcodes();
        } catch (err) {
            showToast(err.message, 'err');
            return;
        }
        openModal({
            title: 'Upravljanje črtnih kod',
            subtitle: 'Povezava črtnih kod z artikli je sinhronizirana z aplikacijo Android',
            bodyHtml: `
                <form id="bcMgrForm" class="card" style="padding:12px;">
                    <div class="form-grid-2">
                        <div class="field">
                            <label for="bmCode">Črtna koda</label>
                            <div class="row-gap">
                                <input id="bmCode" type="text" required placeholder="Vpiši ali skeniraj..." style="flex:1">
                                <button type="button" class="btn btn-primary btn-sm" id="btnBmScan">📷</button>
                            </div>
                        </div>
                        <div class="field">
                            <label for="bmSku">Artikel (SKU)</label>
                            <select id="bmSku" required>
                                ${state.items.map((it) => `<option value="${esc(it.sku)}">${esc(it.sku)} — ${esc(it.name)}</option>`).join('')}
                            </select>
                        </div>
                    </div>
                    <div class="row-gap">
                        <input id="bmBoxNum" type="number" min="1" value="1" style="max-width:90px" title="Škatla">
                        <input id="bmLabel" type="text" placeholder="Opomba (npr. Škatla 1/2 EAN)" style="flex:1">
                        <button type="submit" class="btn btn-success btn-sm" ${state.items.length === 0 ? 'disabled' : ''}>Poveži</button>
                    </div>
                </form>
                <div class="table-wrap" style="max-height:340px;overflow-y:auto;">
                    <table>
                        <thead><tr><th>Črtna koda</th><th>Artikel</th><th>Šk.</th><th></th></tr></thead>
                        <tbody id="bmTableBody">
                            ${state.barcodes.length === 0
                                ? '<tr><td colspan="4" class="muted">Še ni povezanih črtnih kod.</td></tr>'
                                : state.barcodes.map((b) => `
                                    <tr>
                                        <td><span class="barcode-pill">${esc(b.barcode)}</span>${b.label ? `<div class="muted">${esc(b.label)}</div>` : ''}</td>
                                        <td><span class="sku-code">${esc(b.sku)}</span><br><span class="muted">${esc(b.articleName || '—')}</span></td>
                                        <td>${b.boxNum}/${b.boxTotal || 1}</td>
                                        <td><button type="button" class="btn btn-danger btn-sm" data-unpair="${esc(b.barcode)}">Odveži</button></td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>
            `,
            onMount: () => {
                document.getElementById('btnBmScan')?.addEventListener('click', () => {
                    openCameraScanner({
                        title: 'Skeniraj črtno kodo za parjenje',
                        continuous: false,
                        onDetected: (code) => {
                            const inp = document.getElementById('bmCode');
                            if (inp) {
                                inp.value = code;
                                inp.focus();
                            }
                        },
                    });
                });
                document.getElementById('bcMgrForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const barcode = document.getElementById('bmCode').value.trim();
                    const sku = document.getElementById('bmSku').value;
                    if (!barcode || !sku) return;
                    try {
                        await api('barcode_pair', {
                            method: 'POST',
                            body: {
                                barcode,
                                sku,
                                boxNum: parseInt(document.getElementById('bmBoxNum').value, 10) || 1,
                                label: document.getElementById('bmLabel').value.trim(),
                            },
                        });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast(`Povezano: ${barcode} → ${sku}`);
                        renderTabContent();
                        openBarcodeManagerModal();
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });
                document.getElementById('bmTableBody')?.addEventListener('click', async (e) => {
                    const btn = e.target.closest('button[data-unpair]');
                    if (!btn) return;
                    try {
                        await api('barcode_unpair', { method: 'POST', body: { barcode: btn.dataset.unpair } });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast('Črtna koda odstranjena.');
                        renderTabContent();
                        openBarcodeManagerModal();
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });
            },
        });
    }

    function openArticleDetailModal(sku) {
        const it = state.items.find((i) => i.sku === sku);
        if (!it) {
            showToast(`Artikel ${sku} ni bil najden.`, 'err');
            return;
        }
        state.activeDetailSku = sku;
        const isAdmin = state.user?.role === 'admin';
        const locs = collectLocationsForItem(it);
        const barcodes = it.barcodes || [];

        openModal({
            title: `${it.sku} · ${it.name}`,
            subtitle: `${it.category} · ${it.boxTotal} šk. v kompletu · Celotnih kompletov: ${it.completeSets}`,
            bodyHtml: `
                <div class="row-gap" style="justify-content:space-between;margin-bottom:12px;">
                    <div class="row-gap">
                        <span class="pill ${it.completeSets > 0 ? 'ok' : 'danger'}">Kompletov: ${it.completeSets}</span>
                        ${it.hasIncomplete ? '<span class="pill warn">Nepopoln komplet</span>' : ''}
                        ${it.isLowStock ? `<span class="pill danger">Nizka (min ${it.minQuantity})</span>` : ''}
                    </div>
                    <div class="row-gap">
                        <button type="button" class="btn btn-sm" id="btnDetEdit">Uredi artikel</button>
                        ${isAdmin ? '<button type="button" class="btn btn-danger btn-sm" id="btnDetDelete">Izbriši</button>' : ''}
                    </div>
                </div>

                <h4 style="margin:10px 0 6px;">Zaloga po škatlah in policah</h4>
                <div class="table-wrap" style="margin-bottom:12px;">
                    <table>
                        <thead><tr><th>Šk.</th><th>Polica</th><th>Količina</th><th>Akcije</th></tr></thead>
                        <tbody id="detStockTbody">
                            ${locs.length === 0
                                ? '<tr><td colspan="4" class="muted">Ni lokacij zaloge. Dodaj spodaj.</td></tr>'
                                : locs.map((l) => `
                                    <tr>
                                        <td><strong>${l.boxNum}/${it.boxTotal}</strong></td>
                                        <td><strong>${esc(l.shelf)}</strong><div class="muted">${esc(warehouseLabel(l.warehouse))}</div></td>
                                        <td><strong>${l.count}</strong></td>
                                        <td>
                                            <div class="row-gap">
                                                <button type="button" class="btn btn-sm" data-sadj="-1" data-sid="${esc(l.stockId)}" ${l.count <= 0 ? 'disabled' : ''}>−1</button>
                                                <button type="button" class="btn btn-sm btn-success" data-sadj="1" data-sid="${esc(l.stockId)}">+1</button>
                                                <button type="button" class="btn btn-sm" data-smove="${esc(l.stockId)}" ${l.count <= 0 ? 'disabled' : ''}>Premakni</button>
                                            </div>
                                        </td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>

                <form id="detAddStockForm" class="card" style="padding:10px;margin-bottom:12px;">
                    <div class="muted" style="font-weight:700;margin-bottom:6px;">Prevzem / dodaj zalogo na novo ali obstoječo polico</div>
                    <div class="row-gap">
                        <input id="detBoxNum" type="number" min="1" max="${it.boxTotal}" value="1" style="max-width:74px;" title="Škatla">
                        <input id="detShelf" type="text" required placeholder="Polica (npr. Regal B-02)" style="flex:1;min-width:140px;">
                        <input id="detDelta" type="number" min="1" value="1" style="max-width:84px;" title="Količina +">
                        <button type="submit" class="btn btn-primary btn-sm">+ Prevzemi</button>
                    </div>
                </form>

                <div id="detMovePanel" class="card" style="padding:10px;margin-bottom:12px;" hidden>
                    <form id="detMoveForm">
                        <div class="muted" style="font-weight:700;margin-bottom:6px;" id="detMoveTitle">Premik na drugo polico</div>
                        <input type="hidden" id="detMoveFromId">
                        <div class="row-gap">
                            <input id="detMoveToShelf" type="text" required placeholder="Ciljna polica (npr. Prodajne police)" style="flex:1;min-width:150px;">
                            <input id="detMoveQty" type="number" min="1" value="1" style="max-width:84px;">
                            <button type="submit" class="btn btn-primary btn-sm">Premakni</button>
                            <button type="button" class="btn btn-sm" id="btnCancelMove">✕</button>
                        </div>
                    </form>
                </div>

                <h4 style="margin:12px 0 6px;">🔗 Povezane črtne kode (${barcodes.length})</h4>
                <div class="row-gap" style="margin-bottom:8px;">
                    ${barcodes.length === 0
                        ? '<span class="muted">Nobena črtna koda še ni povezana s tem izdelkom.</span>'
                        : barcodes.map((b) => `
                            <span class="barcode-pill">
                                ${esc(b.barcode)} (Šk.${b.boxNum}${b.label ? ` · ${esc(b.label)}` : ''})
                                <button type="button" class="btn btn-sm" style="padding:1px 6px;" data-det-unpair="${esc(b.barcode)}" title="Odstrani povezavo">✕</button>
                            </span>
                        `).join('')}
                </div>
                <form id="detPairBcForm" class="row-gap">
                    <input id="detBcVal" type="text" required placeholder="Črtna koda za povezavo..." style="flex:1;min-width:160px;">
                    <button type="button" class="btn btn-primary btn-sm" id="btnDetScanBc">📷 Skeniraj</button>
                    <input id="detBcBox" type="number" min="1" max="${it.boxTotal}" value="1" style="max-width:74px;" title="Škatla">
                    <button type="submit" class="btn btn-success btn-sm">Poveži</button>
                </form>
            `,
            onMount: () => {
                document.getElementById('btnDetEdit')?.addEventListener('click', () => openArticleEditModal(it));
                document.getElementById('btnDetDelete')?.addEventListener('click', () => {
                    openConfirmModal({
                        title: `Izbrišem ${it.sku}?`,
                        message: `Artikel "${it.name}", vse njegove lokacije zalog in črtne kode bodo trajno izbrisani.`,
                        confirmLabel: 'Trajno izbriši',
                        danger: true,
                        onConfirm: async () => {
                            await api('article_delete', { method: 'POST', body: { sku: it.sku } });
                            await refreshActiveData();
                            updateTopBarMeta();
                            showToast(`Artikel ${it.sku} izbrisan.`);
                            renderTabContent();
                        },
                    });
                });

                document.getElementById('detStockTbody')?.addEventListener('click', async (e) => {
                    const adjBtn = e.target.closest('button[data-sadj]');
                    if (adjBtn) {
                        try {
                            await api('stock_adjust', {
                                method: 'POST',
                                body: { stockId: adjBtn.dataset.sid, delta: Number(adjBtn.dataset.sadj) },
                            });
                            await refreshActiveData();
                            updateTopBarMeta();
                            renderTabContent();
                            openArticleDetailModal(it.sku);
                        } catch (err) {
                            showToast(err.message, 'err');
                        }
                        return;
                    }
                    const mvBtn = e.target.closest('button[data-smove]');
                    if (mvBtn) {
                        const loc = locs.find((l) => l.stockId === mvBtn.dataset.smove);
                        if (!loc) return;
                        document.getElementById('detMovePanel').hidden = false;
                        document.getElementById('detMoveFromId').value = loc.stockId;
                        document.getElementById('detMoveQty').max = String(loc.count);
                        document.getElementById('detMoveQty').value = '1';
                        document.getElementById('detMoveTitle').textContent = `Premik iz ${loc.shelf} (Šk.${loc.boxNum}, na voljo ${loc.count})`;
                        document.getElementById('detMoveToShelf')?.focus();
                    }
                });

                document.getElementById('btnCancelMove')?.addEventListener('click', () => {
                    document.getElementById('detMovePanel').hidden = true;
                });

                document.getElementById('detMoveForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    try {
                        await api('stock_move', {
                            method: 'POST',
                            body: {
                                fromStockId: document.getElementById('detMoveFromId').value,
                                toShelf: document.getElementById('detMoveToShelf').value.trim(),
                                qty: Math.max(1, parseInt(document.getElementById('detMoveQty').value, 10) || 1),
                            },
                        });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast('Zaloga premaknjena.');
                        renderTabContent();
                        openArticleDetailModal(it.sku);
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });

                document.getElementById('detAddStockForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    try {
                        await api('stock_adjust', {
                            method: 'POST',
                            body: {
                                sku: it.sku,
                                boxNum: parseInt(document.getElementById('detBoxNum').value, 10) || 1,
                                shelf: document.getElementById('detShelf').value.trim(),
                                delta: Math.max(1, parseInt(document.getElementById('detDelta').value, 10) || 1),
                            },
                        });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast('Zaloga dodana.');
                        renderTabContent();
                        openArticleDetailModal(it.sku);
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });

                document.getElementById('btnDetScanBc')?.addEventListener('click', () => {
                    openCameraScanner({
                        title: `Poveži črtno kodo za ${it.sku}`,
                        continuous: false,
                        onDetected: async (code) => {
                            try {
                                await api('barcode_pair', {
                                    method: 'POST',
                                    body: {
                                        barcode: code,
                                        sku: it.sku,
                                        boxNum: parseInt(document.getElementById('detBcBox')?.value, 10) || 1,
                                    },
                                });
                                await refreshActiveData();
                                updateTopBarMeta();
                                showToast(`Koda ${code} povezana z ${it.sku}.`);
                                renderTabContent();
                                openArticleDetailModal(it.sku);
                            } catch (err) {
                                showToast(err.message, 'err');
                            }
                        },
                    });
                });

                document.getElementById('detPairBcForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const code = document.getElementById('detBcVal').value.trim();
                    if (!code) return;
                    try {
                        await api('barcode_pair', {
                            method: 'POST',
                            body: {
                                barcode: code,
                                sku: it.sku,
                                boxNum: parseInt(document.getElementById('detBcBox').value, 10) || 1,
                            },
                        });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast(`Koda ${code} povezana z ${it.sku}.`);
                        renderTabContent();
                        openArticleDetailModal(it.sku);
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });

                modalHost.querySelectorAll('[data-det-unpair]').forEach((btn) => {
                    btn.addEventListener('click', async () => {
                        try {
                            await api('barcode_unpair', { method: 'POST', body: { barcode: btn.dataset.detUnpair } });
                            await refreshActiveData();
                            updateTopBarMeta();
                            showToast('Povezava črtne kode odstranjena.');
                            renderTabContent();
                            openArticleDetailModal(it.sku);
                        } catch (err) {
                            showToast(err.message, 'err');
                        }
                    });
                });
            },
        });
    }

    // --- TAB 4: ZALOGA ---
    function getFilteredInventory() {
        const q = state.invQuery.trim().toLowerCase();
        const dir = state.invSortDir === 'desc' ? -1 : 1;
        return state.items.filter((it) => {
            if (state.invChipFilter === 'low' && !it.isLowStock) return false;
            if (state.invChipFilter === 'incomplete' && !it.hasIncomplete) return false;
            if (state.invWhFilter !== 'all') {
                const hasInWh = (it.breakdown || []).some((b) => (b.locations || []).some((l) => l.warehouse === state.invWhFilter && l.count > 0));
                if (!hasInWh) return false;
            }
            return itemMatchesQuery(it, q);
        }).sort((a, b) => {
            let cmp = 0;
            if (state.invSortKey === 'sku') {
                cmp = a.sku.localeCompare(b.sku);
            } else if (state.invSortKey === 'completeSets') {
                cmp = (Number(a.completeSets) || 0) - (Number(b.completeSets) || 0);
            } else if (state.invSortKey === 'primaryShelf') {
                cmp = (a.primaryShelf || '').localeCompare(b.primaryShelf || '', 'sl');
            } else if (state.invSortKey === 'lastUpdated') {
                cmp = (a.lastUpdated || '').localeCompare(b.lastUpdated || '');
            } else {
                cmp = (a.name || '').localeCompare(b.name || '', 'sl');
            }
            if (cmp === 0) cmp = a.sku.localeCompare(b.sku);
            return cmp * dir;
        });
    }

    function renderInventoryRowsOnly() {
        const tbody = document.getElementById('invTableBody');
        if (!tbody) return;
        const filtered = getFilteredInventory();
        if (filtered.length === 0) {
            tbody.innerHTML = `<tr><td colspan="7" class="muted">Ni artiklov za ta filter.</td></tr>`;
            return;
        }
        tbody.innerHTML = filtered.map((it) => {
            const locSummary = (it.breakdown || []).map((b) => {
                const txt = (b.locations || []).filter((l) => l.count > 0).map((l) => `${l.name}: ${l.count}`).join(', ');
                return it.boxTotal > 1 ? `Šk.${b.boxNum}: ${txt || '0'}` : (txt || '—');
            }).join(' · ');
            const bcBadges = (it.barcodes || []).slice(0, 2).map((b) => `<span class="barcode-pill">${esc(b.barcode)}</span>`).join(' ');
            const bcMore = (it.barcodes || []).length > 2 ? `<span class="muted">+${it.barcodes.length - 2}</span>` : '';

            let boxChipsHtml = '';
            if (it.boxTotal > 1 && (it.breakdown || []).length > 0) {
                const maxBox = Math.max(...it.breakdown.map((x) => Number(x.count) || 0));
                boxChipsHtml = `<div class="box-chip-strip">
                    ${it.breakdown.map((b) => {
                        const c = Number(b.count) || 0;
                        const cls = c <= 0 ? 'zero' : (it.hasIncomplete && c < maxBox ? 'short' : '');
                        return `<span class="box-chip ${cls}">Šk.${b.boxNum}: ${c}</span>`;
                    }).join('')}
                </div>`;
            }

            let quickAdjHtml = '';
            if (it.boxTotal <= 1) {
                const boxLocs = it.breakdown?.[0]?.locations || [];
                const mainLoc = boxLocs.find((l) => l.count > 0) || boxLocs[0] || null;
                const fallbackShelf = (it.primaryShelf && it.primaryShelf !== 'Brez lokacije') ? it.primaryShelf : 'A/0/0';
                const targetShelf = (mainLoc?.name && mainLoc.name !== 'Brez lokacije') ? mainLoc.name : fallbackShelf;
                const targetWh = mainLoc?.warehouse || it.primaryWarehouse || 'zgornje';
                const sid = mainLoc?.stockId || '';
                const canDec = (mainLoc ? Number(mainLoc.count) : Number(it.completeSets)) > 0;
                quickAdjHtml = `
                    <div class="row-gap" style="flex-wrap:nowrap;gap:4px;">
                        <button type="button" class="btn btn-sm btn-danger" ${canDec ? '' : 'disabled'} data-inv-adj="${esc(it.sku)}" data-sid="${esc(sid)}" data-shelf="${esc(targetShelf)}" data-wh="${esc(targetWh)}" data-delta="-1" title="-1 na ${esc(targetShelf)}">−1</button>
                        <button type="button" class="btn btn-sm btn-success" data-inv-adj="${esc(it.sku)}" data-sid="${esc(sid)}" data-shelf="${esc(targetShelf)}" data-wh="${esc(targetWh)}" data-delta="1" title="+1 na ${esc(targetShelf)}">+1</button>
                    </div>
                `;
            } else {
                quickAdjHtml = `<button type="button" class="btn btn-sm" data-open-art="${esc(it.sku)}">± Škatle</button>`;
            }

            return `
                <tr>
                    <td>
                        <div class="sku-code">${esc(it.sku)}</div>
                        <div style="margin-top:2px;">${bcBadges} ${bcMore}</div>
                    </td>
                    <td>
                        <strong>${esc(it.name)}</strong>
                        <div class="muted">${esc(it.category)} · ${it.boxTotal} šk.</div>
                        ${boxChipsHtml}
                    </td>
                    <td>
                        <span class="pill ${it.completeSets > 0 ? 'ok' : 'danger'}">${it.completeSets}</span>
                        ${it.hasIncomplete ? ' <span class="pill warn">Nepopoln</span>' : ''}
                        ${it.isLowStock ? ` <span class="pill danger">Min ${it.minQuantity}</span>` : ''}
                    </td>
                    <td><strong>${esc(it.primaryShelf || '—')}</strong></td>
                    <td class="muted">${esc(locSummary || '—')}</td>
                    <td>${quickAdjHtml}</td>
                    <td>
                        <button type="button" class="btn btn-sm" data-open-art="${esc(it.sku)}">Podrobnosti</button>
                    </td>
                </tr>
            `;
        }).join('');
    }

    function exportInventoryCsv(rows) {
        const lines = ['"SKU";"Naziv";"Kategorija";"Škatle";"Popolni kompleti";"Glavni regal";"Prodajalna";"Zgornje";"Spodnje"'];
        for (const it of rows) {
            lines.push(`"${it.sku}";"${it.name.replace(/"/g, '""')}";"${it.category}";${it.boxTotal};${it.completeSets};"${(it.primaryShelf || '').replace(/"/g, '""')}";${it.storeQuantity};${it.zgornjeQuantity};${it.spodnjeQuantity}`);
        }
        const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = `zaloga-skladisce-${new Date().toISOString().slice(0, 10)}.csv`;
        a.click();
        URL.revokeObjectURL(a.href);
    }

    function renderZalogaTab(container) {
        const lowCount = state.items.filter((i) => i.isLowStock).length;
        const incCount = state.items.filter((i) => i.hasIncomplete).length;
        const sortInd = (key) => state.invSortKey === key
            ? `<span class="th-sort-ind">${state.invSortDir === 'desc' ? '▼' : '▲'}</span>`
            : '';

        container.innerHTML = `
            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">Pregled zaloge (${state.items.length} artiklov)</h2>
                    <div class="row-gap">
                        <button type="button" class="btn btn-primary btn-sm" id="btnInvAddNew">+ Nov artikel</button>
                        <button type="button" class="btn btn-sm" id="btnInvBarcodes">🔗 Črtne kode</button>
                        <button type="button" class="btn btn-sm" id="btnInvScan">📷 Skeniraj</button>
                        <button type="button" class="btn btn-sm" id="btnInvCsv">Izvoz CSV</button>
                    </div>
                </div>
                <div class="field">
                    <input id="invSearchInput" type="text" value="${esc(state.invQuery)}" placeholder="Išči šifro (SKU), naziv, regal ali črtno kodo (+ Enter za odprtje)...">
                </div>
                <div class="chips" id="invChipsHost">
                    <button type="button" class="chip ${state.invChipFilter === 'all' && state.invWhFilter === 'all' ? 'active' : ''}" data-inv-chip="all" data-inv-wh="all">Vse lokacije</button>
                    <button type="button" class="chip ${state.invChipFilter === 'low' ? 'active' : ''}" data-inv-chip="low">Nizka zaloga (${lowCount})</button>
                    <button type="button" class="chip ${state.invChipFilter === 'incomplete' ? 'active' : ''}" data-inv-chip="incomplete">Nepopolni (${incCount})</button>
                    ${state.warehouses.map((w) => `<button type="button" class="chip ${state.invWhFilter === w.id ? 'active' : ''}" data-inv-wh="${esc(w.id)}">${esc(w.name)}</button>`).join('')}
                </div>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th class="th-sort" data-inv-sort="sku">SKU / Kode${sortInd('sku')}</th>
                                <th class="th-sort" data-inv-sort="name">Artikel${sortInd('name')}</th>
                                <th class="th-sort" data-inv-sort="completeSets">Kompleti${sortInd('completeSets')}</th>
                                <th class="th-sort" data-inv-sort="primaryShelf">Glavni regal${sortInd('primaryShelf')}</th>
                                <th>Lokacije</th>
                                <th>Hitri ±1</th>
                                <th class="th-sort" data-inv-sort="lastUpdated">Posod.${sortInd('lastUpdated')}</th>
                            </tr>
                        </thead>
                        <tbody id="invTableBody"></tbody>
                    </table>
                </div>
            </div>
        `;

        renderInventoryRowsOnly();

        const invInp = document.getElementById('invSearchInput');
        invInp?.addEventListener('input', () => {
            state.invQuery = invInp.value;
            renderInventoryRowsOnly();
        });
        invInp?.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                const term = invInp.value.trim();
                if (!term) return;
                const hit = findItemByCodeOrQuery(term);
                if (hit) {
                    e.preventDefault();
                    openArticleDetailModal(hit.item.sku);
                }
            }
        });

        container.querySelectorAll('th[data-inv-sort]').forEach((th) => {
            th.addEventListener('click', () => {
                const key = th.dataset.invSort;
                if (state.invSortKey === key) {
                    state.invSortDir = state.invSortDir === 'asc' ? 'desc' : 'asc';
                } else {
                    state.invSortKey = key;
                    state.invSortDir = key === 'lastUpdated' ? 'desc' : 'asc';
                }
                renderTabContent();
            });
        });

        document.getElementById('btnInvAddNew')?.addEventListener('click', () => openArticleEditModal(null));
        document.getElementById('btnInvBarcodes')?.addEventListener('click', () => openBarcodeManagerModal());
        document.getElementById('btnInvCsv')?.addEventListener('click', () => exportInventoryCsv(getFilteredInventory()));
        document.getElementById('btnInvScan')?.addEventListener('click', () => {
            openCameraScanner({
                title: 'Skeniraj kodo izdelka ali regala',
                continuous: false,
                onDetected: (code) => {
                    const shelfQr = extractShelfQrCode(code);
                    if (shelfQr) {
                        state.invQuery = shelfQr;
                        state.invChipFilter = 'all';
                        state.invWhFilter = 'all';
                        showToast(`Filtrirano po regalu: ${shelfQr}`);
                        renderTabContent();
                        return;
                    }
                    const hit = findItemByCodeOrQuery(code);
                    if (hit) {
                        openArticleDetailModal(hit.item.sku);
                    } else {
                        openPairUnknownBarcodeModal(code);
                    }
                },
            });
        });

        document.getElementById('invChipsHost')?.addEventListener('click', (e) => {
            const btn = e.target.closest('button.chip');
            if (!btn) return;
            if (btn.dataset.invChip === 'all') {
                state.invChipFilter = 'all';
                state.invWhFilter = 'all';
            } else if (btn.dataset.invChip) {
                state.invChipFilter = state.invChipFilter === btn.dataset.invChip ? 'all' : btn.dataset.invChip;
            } else if (btn.dataset.invWh) {
                state.invWhFilter = state.invWhFilter === btn.dataset.invWh ? 'all' : btn.dataset.invWh;
            }
            renderTabContent();
        });

        document.getElementById('invTableBody')?.addEventListener('click', async (e) => {
            const adjBtn = e.target.closest('button[data-inv-adj]');
            if (adjBtn) {
                const delta = Number(adjBtn.dataset.delta);
                const sid = adjBtn.dataset.sid;
                adjBtn.disabled = true;
                try {
                    const body = sid
                        ? { stockId: sid, delta, note: 'Hitra spletna sprememba (±1)' }
                        : {
                            sku: adjBtn.dataset.invAdj,
                            boxNum: 1,
                            shelf: adjBtn.dataset.shelf || 'A/0/0',
                            warehouse: adjBtn.dataset.wh || 'zgornje',
                            delta,
                            note: 'Hitra spletna sprememba (±1)',
                        };
                    await api('stock_adjust', { method: 'POST', body });
                    await refreshActiveData();
                    updateTopBarMeta();
                    showToast(`${adjBtn.dataset.invAdj}: ${delta > 0 ? '+1' : '-1'} kos`);
                    renderTabContent();
                } catch (err) {
                    adjBtn.disabled = false;
                    showToast(err.message, 'err');
                }
                return;
            }
            const btn = e.target.closest('button[data-open-art]');
            if (btn) openArticleDetailModal(btn.dataset.openArt);
        });
    }

    function getQrHelper() {
        return window.SkladisceShelfQrPdf || null;
    }

    function renderQrPreviewAsync(previewCode) {
        const host = document.getElementById('qrSvgPreviewHost');
        const qrApi = getQrHelper();
        if (!host || !qrApi || !previewCode) return;
        host.innerHTML = '<div class="muted" style="text-align:center;">Nalagam predogled...</div>';
        qrApi.ensureZxing().then((zx) => {
            const curHost = document.getElementById('qrSvgPreviewHost');
            if (!curHost) return;
            curHost.innerHTML = qrApi.renderLabelSvg(previewCode, zx);
        }).catch((err) => {
            const curHost = document.getElementById('qrSvgPreviewHost');
            if (curHost) {
                curHost.innerHTML = `<div class="muted" style="padding:12px;text-align:center;">${esc(err?.message || 'Predogled ni na voljo.')}</div>`;
            }
        });
    }

    function buildQrLabelsSubTabHtml() {
        const qrApi = getQrHelper();
        if (!qrApi) {
            return '<div class="card"><p class="muted">Modul shelf-qr-pdf.js ni naložen. Osveži stran.</p></div>';
        }
        const layout = state.shelfQrLayout ? qrApi.sanitizeLayout(state.shelfQrLayout) : qrApi.createDefaultLayout();
        state.shelfQrLayout = layout;

        const allCodes = qrApi.buildShelfCodes(layout);
        const activeLetters = qrApi.getActiveLetters(layout);
        const totalRacks = Object.keys(layout.racks || {}).length;
        const previewCode = (state.shelfQrPreviewCode && allCodes.includes(state.shelfQrPreviewCode))
            ? state.shelfQrPreviewCode
            : (allCodes[0] || '');
        state.shelfQrPreviewCode = previewCode;

        const rowCardsHtml = activeLetters.length === 0
            ? `
                <div class="empty-hero" style="margin-bottom:0;">
                    <h3 style="margin:0 0 6px;">Nobena polica še ni izbrana</h3>
                    <p class="muted" style="margin:0;">Izberi obseg zgoraj (npr. A–R, regali 0–3, 3 police) ali klikni posamezno črko vrst A–Z.</p>
                </div>
            `
            : activeLetters.map((letter) => {
                const rowCodes = qrApi.buildShelfCodes(layout, letter);
                const rowActiveRacks = qrApi.RACKS.filter((r) => qrApi.getRackCount(layout, letter, r) > 0).length;
                const rackTiles = qrApi.RACKS.map((rack) => {
                    const cnt = qrApi.getRackCount(layout, letter, rack);
                    const rackKey = `${letter}/${rack}`;
                    const codes = qrApi.getShelfCodesForRack(letter, rack, cnt);
                    const btns = [0, 1, 2, 3, 4, 5, 6].map((n) => `
                        <button type="button"
                                class="qr-shelf-btn ${n === 0 ? 'off' : ''} ${cnt === n ? 'active' : ''}"
                                data-qr-rack="${rackKey}"
                                data-count="${n}"
                                title="${n === 0 ? 'Izključi regal' : `${n} polic (0–${n - 1})`}">${n}</button>
                    `).join('');
                    return `
                        <div class="qr-rack-tile ${cnt > 0 ? 'active' : 'inactive'}">
                            <div class="qr-rack-title">
                                <span>Regal ${rackKey}</span>
                                <span class="pill ${cnt > 0 ? 'info' : ''}" style="padding:2px 7px;font-size:11px;">${cnt > 0 ? `${cnt} pol.` : 'Izkl.'}</span>
                            </div>
                            <div class="qr-shelf-btns">${btns}</div>
                            <div class="qr-codes-hint">${codes.length > 0 ? esc(codes.join(', ')) : 'Ni izbran'}</div>
                        </div>
                    `;
                }).join('');

                const quickBtns = [1, 2, 3, 4, 5, 6].map((n) => `
                    <button type="button" class="btn btn-sm" data-qr-row-all="${letter}" data-count="${n}" title="Nastavi vse aktivne regale v vrsti ${letter} na ${n} polic">${n}</button>
                `).join('');

                return `
                    <div class="qr-row-card">
                        <div class="qr-row-head">
                            <div>
                                <strong style="font-size:15px;">Vrsta ${letter}</strong>
                                <span class="muted" style="margin-left:8px;">${rowActiveRacks} regali · ${rowCodes.length} polic</span>
                            </div>
                            <div class="row-gap">
                                <span class="muted" style="font-size:12px;">Vsi v ${letter}:</span>
                                ${quickBtns}
                                <button type="button" class="btn btn-sm" data-qr-row-pdf="${letter}" ${rowCodes.length === 0 ? 'disabled' : ''}>PDF ${letter} (${rowCodes.length})</button>
                                <button type="button" class="btn btn-danger btn-sm" data-qr-row-off="${letter}" title="Izključi vrsto ${letter}">✕</button>
                            </div>
                        </div>
                        <div class="qr-rack-grid">${rackTiles}</div>
                    </div>
                `;
            }).join('');

        return `
            <div class="grid-2">
                <div>
                    <div class="card">
                        <div class="card-head">
                            <div>
                                <h2 class="card-title">Hitra izbira obsega regalov</h2>
                                <div class="muted">Vsak regal lahko ima od 0 do 6 polic (nivo 0–5, največ od A/0/0 do Z/5/5).</div>
                            </div>
                        </div>
                        <div class="qr-range-grid" style="margin-bottom:12px;">
                            <div class="field" style="margin-bottom:0;">
                                <label for="qrLetterFrom">Vrsta od</label>
                                <select id="qrLetterFrom">${qrApi.LETTERS.map((l) => `<option value="${l}" ${layout.letterFrom === l ? 'selected' : ''}>${l}</option>`).join('')}</select>
                            </div>
                            <div class="field" style="margin-bottom:0;">
                                <label for="qrLetterTo">Vrsta do</label>
                                <select id="qrLetterTo">${qrApi.LETTERS.map((l) => `<option value="${l}" ${layout.letterTo === l ? 'selected' : ''}>${l}</option>`).join('')}</select>
                            </div>
                            <div class="field" style="margin-bottom:0;">
                                <label for="qrRackFrom">Regali od</label>
                                <select id="qrRackFrom">${qrApi.RACKS.map((r) => `<option value="${r}" ${layout.rackFrom === r ? 'selected' : ''}>${r}</option>`).join('')}</select>
                            </div>
                            <div class="field" style="margin-bottom:0;">
                                <label for="qrRackTo">Regali do</label>
                                <select id="qrRackTo">${qrApi.RACKS.map((r) => `<option value="${r}" ${layout.rackTo === r ? 'selected' : ''}>${r}</option>`).join('')}</select>
                            </div>
                            <div class="field" style="margin-bottom:0;">
                                <label for="qrDefShelves">Privzeto polic</label>
                                <select id="qrDefShelves">${[1, 2, 3, 4, 5, 6].map((n) => `<option value="${n}" ${layout.defaultShelves === n ? 'selected' : ''}>${n} (0–${n - 1})</option>`).join('')}</select>
                            </div>
                        </div>
                        <div class="row-gap" style="margin-bottom:14px;">
                            <button type="button" class="btn btn-primary" id="btnQrApplyRange">Uporabi obseg</button>
                            <button type="button" class="btn" id="btnQrResetDefault">Privzeto (A–R, 0–3, 3 pol.)</button>
                            <button type="button" class="btn btn-danger" id="btnQrClearAll">Počisti vse</button>
                        </div>
                        <div class="muted" style="font-weight:700;margin-bottom:6px;">Hiter vklop / izklop posamezne vrste (A–Z):</div>
                        <div class="qr-letter-bar">
                            ${qrApi.LETTERS.map((l) => {
                                const isOn = activeLetters.includes(l);
                                return `<button type="button" class="qr-letter-chip ${isOn ? 'active' : ''}" data-qr-toggle="${l}">${l}</button>`;
                            }).join('')}
                        </div>
                    </div>

                    <div class="card">
                        <div class="card-head">
                            <h2 class="card-title">Prilagoditev števila polic po regalu</h2>
                            <span class="pill info">${activeLetters.length} vrst · ${totalRacks} regalov</span>
                        </div>
                        ${rowCardsHtml}
                    </div>
                </div>

                <div class="qr-sticky-panel">
                    <div class="card">
                        <div class="card-head">
                            <h2 class="card-title">Tisk 6 × 6 cm nalepk</h2>
                            <span class="pill ok">${allCodes.length} strani</span>
                        </div>
                        <p class="muted" style="margin-top:0;">Vsaka polica dobi svojo 60 × 60 mm stran v PDF dokumentu (vsebina QR: <code>REGAL:A/0/0</code>).</p>
                        ${allCodes.length > 0 ? `
                            <div class="field">
                                <label for="qrPreviewSelect">Predogled nalepke (6 × 6 cm)</label>
                                <select id="qrPreviewSelect">
                                    ${allCodes.map((c) => `<option value="${esc(c)}" ${c === previewCode ? 'selected' : ''}>${esc(c)}</option>`).join('')}
                                </select>
                            </div>
                            <div class="qr-preview-box" id="qrSvgPreviewHost"></div>
                        ` : '<div class="muted" style="padding:18px 0;text-align:center;">Izberi vsaj eno polico za predogled.</div>'}
                        <div style="display:flex;flex-direction:column;gap:8px;margin-top:12px;">
                            <button type="button" class="btn btn-primary" id="btnQrDownloadAll" ${allCodes.length === 0 ? 'disabled' : ''}>
                                📄 Prenesi PDF (${allCodes.length} nalepk · 6×6 cm)
                            </button>
                            <button type="button" class="btn" id="btnQrOpenPdfTab" ${allCodes.length === 0 ? 'disabled' : ''}>
                                🖨️ Odpri PDF v novem zavihku za tisk
                            </button>
                        </div>
                        ${allCodes.length > 0 ? `
                            <details style="margin-top:12px;">
                                <summary class="muted" style="cursor:pointer;font-weight:700;">Seznam vseh izbranih polic (${allCodes.length})</summary>
                                <div class="qr-codes-hint" style="margin-top:8px;max-height:160px;overflow-y:auto;">${esc(allCodes.join(', '))}</div>
                            </details>
                        ` : ''}
                    </div>
                </div>
            </div>
        `;
    }

    function bindQrLabelsHandlers(container) {
        const qrApi = getQrHelper();
        if (!qrApi) return;

        const rerenderKeepingScroll = () => {
            const y = window.scrollY;
            renderTabContent();
            window.scrollTo(0, y);
        };

        if (state.shelfQrPreviewCode) {
            renderQrPreviewAsync(state.shelfQrPreviewCode);
        }

        document.getElementById('btnQrApplyRange')?.addEventListener('click', () => {
            const next = qrApi.applyRange(state.shelfQrLayout, {
                letterFrom: document.getElementById('qrLetterFrom')?.value,
                letterTo: document.getElementById('qrLetterTo')?.value,
                rackFrom: document.getElementById('qrRackFrom')?.value,
                rackTo: document.getElementById('qrRackTo')?.value,
                defaultShelves: document.getElementById('qrDefShelves')?.value,
            });
            saveShelfQrLayout(next);
            const cnt = qrApi.buildShelfCodes(next).length;
            showToast(`Nastavljen obseg ${next.letterFrom}–${next.letterTo}, regali ${next.rackFrom}–${next.rackTo} (${cnt} nalepk).`);
            rerenderKeepingScroll();
        });

        document.getElementById('btnQrResetDefault')?.addEventListener('click', () => {
            const next = qrApi.createDefaultLayout();
            saveShelfQrLayout(next);
            showToast('Ponastavljeno na privzeti obseg (A–R, 0–3, 3 police).');
            rerenderKeepingScroll();
        });

        document.getElementById('btnQrClearAll')?.addEventListener('click', () => {
            saveShelfQrLayout(qrApi.clearLayout(state.shelfQrLayout));
            showToast('Vsi regali počiščeni.');
            rerenderKeepingScroll();
        });

        container.querySelectorAll('[data-qr-toggle]').forEach((btn) => {
            btn.addEventListener('click', () => {
                saveShelfQrLayout(qrApi.toggleLetter(state.shelfQrLayout, btn.dataset.qrToggle));
                rerenderKeepingScroll();
            });
        });

        container.querySelectorAll('[data-qr-rack]').forEach((btn) => {
            btn.addEventListener('click', () => {
                const [letter, rackStr] = btn.dataset.qrRack.split('/');
                const count = Number(btn.dataset.count || 0);
                const rack = Number(rackStr || 0);
                saveShelfQrLayout(qrApi.setRackShelves(state.shelfQrLayout, letter, rack, count));
                if (count > 0) state.shelfQrPreviewCode = `${letter}/${rack}/0`;
                rerenderKeepingScroll();
            });
        });

        container.querySelectorAll('[data-qr-row-all]').forEach((btn) => {
            btn.addEventListener('click', () => {
                const letter = btn.dataset.qrRowAll;
                const count = Number(btn.dataset.count || 1);
                saveShelfQrLayout(qrApi.setLetterAllRacks(state.shelfQrLayout, letter, count));
                rerenderKeepingScroll();
            });
        });

        container.querySelectorAll('[data-qr-row-off]').forEach((btn) => {
            btn.addEventListener('click', () => {
                const letter = btn.dataset.qrRowOff;
                saveShelfQrLayout(qrApi.setLetterAllRacks(state.shelfQrLayout, letter, 0));
                rerenderKeepingScroll();
            });
        });

        container.querySelectorAll('[data-qr-row-pdf]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                const letter = btn.dataset.qrRowPdf;
                const codes = qrApi.buildShelfCodes(state.shelfQrLayout, letter);
                if (codes.length === 0) return;
                const orig = btn.textContent;
                btn.disabled = true;
                btn.textContent = 'PDF...';
                try {
                    await qrApi.downloadPdf(codes, `QR_Nalepke_Vrsta_${letter}_6x6cm_${codes.length}x.pdf`);
                    showToast(`Prenesen 6×6 cm PDF za vrsto ${letter} (${codes.length} strani).`);
                } catch (err) {
                    showToast(err.message || 'Napaka pri generiranju PDF.', 'err');
                } finally {
                    btn.disabled = false;
                    btn.textContent = orig;
                }
            });
        });

        document.getElementById('qrPreviewSelect')?.addEventListener('change', (e) => {
            state.shelfQrPreviewCode = e.target.value;
            renderQrPreviewAsync(state.shelfQrPreviewCode);
        });

        document.getElementById('btnQrDownloadAll')?.addEventListener('click', async () => {
            const btn = document.getElementById('btnQrDownloadAll');
            const codes = qrApi.buildShelfCodes(state.shelfQrLayout);
            if (codes.length === 0) return;
            const orig = btn.textContent;
            btn.disabled = true;
            btn.textContent = 'Generiram 6×6 cm PDF...';
            try {
                await qrApi.downloadPdf(codes, `QR_Nalepke_Regali_6x6cm_${codes.length}x.pdf`);
                showToast(`PDF s ${codes.length} nalepkami (6×6 cm) prenesen.`);
            } catch (err) {
                showToast(err.message || 'Napaka pri generiranju PDF.', 'err');
            } finally {
                btn.disabled = false;
                btn.textContent = orig;
            }
        });

        document.getElementById('btnQrOpenPdfTab')?.addEventListener('click', async () => {
            const btn = document.getElementById('btnQrOpenPdfTab');
            const codes = qrApi.buildShelfCodes(state.shelfQrLayout);
            if (codes.length === 0) return;
            const orig = btn.textContent;
            btn.disabled = true;
            btn.textContent = 'Odpiram PDF...';
            try {
                await qrApi.openPdfInNewTab(codes);
            } catch (err) {
                showToast(err.message || 'Napaka pri odpiranju PDF.', 'err');
            } finally {
                btn.disabled = false;
                btn.textContent = orig;
            }
        });
    }

    // --- TAB 5: POLICE & ŠKATLE ---
    function renderPoliceTab(container) {
        const pending = state.replenishments.filter((r) => r.status === 'pending');
        const completed = state.replenishments.filter((r) => r.status === 'completed');
        const isAdmin = state.user?.role === 'admin';
        const qrTotalCount = getQrHelper() ? getQrHelper().buildShelfCodes(state.shelfQrLayout).length : 0;

        let subHtml = '';
        if (state.policeSubTab === 'replenish') {
            subHtml = `
                <div class="grid-2">
                    <div class="card">
                        <div class="card-head">
                            <h2 class="card-title">Seznam za dopolnitev polic (${pending.length} čakajočih)</h2>
                            ${completed.length > 0 ? `<button type="button" class="btn btn-sm" id="btnRepClearDone">Počisti zaključene (${completed.length})</button>` : ''}
                        </div>
                        <div class="table-wrap">
                            <table>
                                <thead><tr><th>Artikel</th><th>Ciljna polica</th><th>Izvor</th><th>Kol.</th><th>Status</th></tr></thead>
                                <tbody id="repTbody">
                                    ${state.replenishments.length === 0
                                        ? '<tr><td colspan="5" class="muted">Seznam za dopolnitev je prazen.</td></tr>'
                                        : state.replenishments.map((r) => `
                                            <tr>
                                                <td><span class="sku-code">${esc(r.sku)}</span><br>${esc(r.name)}</td>
                                                <td><strong>${esc(r.targetShelf)}</strong></td>
                                                <td class="muted">${esc(r.sourceLocation)}</td>
                                                <td><strong>${r.neededQty}</strong></td>
                                                <td>
                                                    ${r.status === 'pending'
                                                        ? `<button type="button" class="btn btn-success btn-sm" data-rep-done="${r.id}">✓ Dopolnjeno</button>`
                                                        : '<span class="pill ok">Zaključeno</span>'}
                                                </td>
                                            </tr>
                                        `).join('')}
                                </tbody>
                            </table>
                        </div>
                    </div>

                    <div class="card">
                        <h2 class="card-title" style="margin-bottom:12px;">Dodaj zahtevo za dopolnitev</h2>
                        <form id="repAddForm">
                            <div class="field">
                                <label for="repSku">Šifra (SKU) ali črtna koda</label>
                                <div class="row-gap">
                                    <input id="repSku" type="text" required placeholder="Vpiši SKU ali skeniraj..." style="flex:1">
                                    <button type="button" class="btn btn-primary btn-sm" id="btnRepScan">📷</button>
                                </div>
                            </div>
                            <div class="form-grid-2">
                                <div class="field">
                                    <label for="repQty">Potrebna količina</label>
                                    <input id="repQty" type="number" min="1" value="1">
                                </div>
                                <div class="field">
                                    <label for="repShelf">Ciljna polica</label>
                                    <input id="repShelf" type="text" value="Prodajne police">
                                </div>
                            </div>
                            <button type="submit" class="btn btn-primary" style="width:100%;">Dodaj na dopolnitev</button>
                        </form>
                    </div>
                </div>
            `;
        } else if (state.policeSubTab === 'mixed') {
            subHtml = `
                <div class="card">
                    <div class="card-head">
                        <h2 class="card-title">Mešane škatle (${state.mixedBoxes.length})</h2>
                    </div>
                    ${state.mixedBoxes.length === 0
                        ? '<p class="muted">Trenutno ni evidentiranih mešanih škatel.</p>'
                        : `
                            <div class="table-wrap">
                                <table>
                                    <thead><tr><th>Škatla</th><th>Polica / Skladišče</th><th>Vsebina</th><th>Opomba</th></tr></thead>
                                    <tbody>
                                        ${state.mixedBoxes.map((mb) => `
                                            <tr>
                                                <td><strong>#${esc(mb.boxNumber)}</strong><div class="muted">${esc(mb.boxId)}</div></td>
                                                <td><strong>${esc(mb.shelf)}</strong><div class="muted">${esc(warehouseLabel(mb.warehouse))}</div></td>
                                                <td>
                                                    ${(mb.items || []).map((x) => `<div><span class="sku-code">${esc(x.sku)}</span> ${esc(x.itemName || x.name || '')} (<strong>${x.qty ?? x.count ?? 0}</strong>)</div>`).join('') || `${mb.totalItems} kosov`}
                                                </td>
                                                <td class="muted">${esc(mb.notes || '—')}</td>
                                            </tr>
                                        `).join('')}
                                    </tbody>
                                </table>
                            </div>
                        `}
                </div>
            `;
        } else if (state.policeSubTab === 'warehouses') {
            subHtml = `
                <div class="grid-2">
                    <div class="card">
                        <h2 class="card-title" style="margin-bottom:12px;">Skladišča in cone (${state.warehouses.length})</h2>
                        <div class="table-wrap">
                            <table>
                                <thead><tr><th>ID</th><th>Naziv</th><th>Tip</th></tr></thead>
                                <tbody>
                                    ${state.warehouses.map((w) => `
                                        <tr>
                                            <td class="sku-code">${esc(w.id)}</td>
                                            <td><strong>${esc(w.name)}</strong></td>
                                            <td><span class="pill ${w.isStore ? 'info' : 'ok'}">${w.isStore ? 'Prodajalna' : 'Skladišče'}</span></td>
                                        </tr>
                                    `).join('')}
                                </tbody>
                            </table>
                        </div>
                    </div>
                    ${isAdmin ? `
                        <div class="card">
                            <h2 class="card-title" style="margin-bottom:12px;">Dodaj novo skladišče</h2>
                            <form id="whAddForm">
                                <div class="field">
                                    <label for="whName">Naziv skladišča</label>
                                    <input id="whName" type="text" required placeholder="npr. Zunanji šotor">
                                </div>
                                <div class="form-grid-2">
                                    <div class="field">
                                        <label for="whId">Kratki ID (opcijsko)</label>
                                        <input id="whId" type="text" placeholder="npr. sotor">
                                    </div>
                                    <div class="field">
                                        <label for="whColor">Barva</label>
                                        <input id="whColor" type="text" value="#38bdf8" pattern="^#[0-9A-Fa-f]{6}$">
                                    </div>
                                </div>
                                <label class="row-gap muted" style="margin-bottom:12px;cursor:pointer;">
                                    <input type="checkbox" id="whIsStore" style="width:auto;"> Označi kot prodajno polico (Prodajalna)
                                </label>
                                <button type="submit" class="btn btn-primary">Dodaj skladišče</button>
                            </form>
                        </div>
                    ` : ''}
                </div>
            `;
        } else {
            subHtml = buildQrLabelsSubTabHtml();
        }

        container.innerHTML = `
            <div class="subtabs">
                <button type="button" class="tab-btn ${state.policeSubTab === 'replenish' ? 'active' : ''}" data-psub="replenish">Dopolnitev polic (${pending.length})</button>
                <button type="button" class="tab-btn ${state.policeSubTab === 'mixed' ? 'active' : ''}" data-psub="mixed">Mešane škatle (${state.mixedBoxes.length})</button>
                <button type="button" class="tab-btn ${state.policeSubTab === 'warehouses' ? 'active' : ''}" data-psub="warehouses">Skladišča (${state.warehouses.length})</button>
                <button type="button" class="tab-btn ${state.policeSubTab === 'qrlabels' ? 'active' : ''}" data-psub="qrlabels">🏷️ QR nalepke (6×6 cm · ${qrTotalCount})</button>
            </div>
            ${subHtml}
        `;

        container.querySelectorAll('[data-psub]').forEach((b) => {
            b.addEventListener('click', () => {
                state.policeSubTab = b.dataset.psub;
                renderTabContent();
            });
        });

        if (state.policeSubTab === 'qrlabels') {
            bindQrLabelsHandlers(container);
            return;
        }

        document.getElementById('btnRepScan')?.addEventListener('click', () => {
            openCameraScanner({
                title: 'Skeniraj kodo za dopolnitev police',
                continuous: false,
                onDetected: (code) => {
                    const inp = document.getElementById('repSku');
                    if (inp) inp.value = code;
                },
            });
        });

        document.getElementById('repAddForm')?.addEventListener('submit', async (e) => {
            e.preventDefault();
            try {
                await api('replenishment_add', {
                    method: 'POST',
                    body: {
                        sku: document.getElementById('repSku').value.trim(),
                        neededQty: parseInt(document.getElementById('repQty').value, 10) || 1,
                        targetShelf: document.getElementById('repShelf').value.trim() || 'Prodajne police',
                    },
                });
                await loadPoliceData();
                updateTopBarMeta();
                showToast('Zahteva za dopolnitev dodana.');
                renderTabContent();
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('repTbody')?.addEventListener('click', async (e) => {
            const btn = e.target.closest('button[data-rep-done]');
            if (!btn) return;
            try {
                await api('replenishment_complete', { method: 'POST', body: { id: Number(btn.dataset.repDone) } });
                await Promise.all([refreshActiveData(), loadPoliceData()]);
                updateTopBarMeta();
                showToast('Dopolnitev označena kot zaključena.');
                renderTabContent();
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('btnRepClearDone')?.addEventListener('click', async () => {
            try {
                await api('replenishment_clear', { method: 'POST', body: {} });
                await loadPoliceData();
                showToast('Zaključene zahteve počiščene.');
                renderTabContent();
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('whAddForm')?.addEventListener('submit', async (e) => {
            e.preventDefault();
            try {
                await api('warehouse_add', {
                    method: 'POST',
                    body: {
                        name: document.getElementById('whName').value.trim(),
                        id: document.getElementById('whId').value.trim(),
                        colorHex: document.getElementById('whColor').value.trim(),
                        isStore: document.getElementById('whIsStore').checked,
                    },
                });
                await loadInventory();
                updateTopBarMeta();
                showToast('Novo skladišče dodano.');
                renderTabContent();
            } catch (err) {
                showToast(err.message, 'err');
            }
        });
    }

    // --- TAB 6: PREMIKI ---
    function exportLogsCsv() {
        const lines = ['"Čas";"Tip";"SKU";"Artikel";"Sprememba";"Preostalo";"Polica";"Opomba";"Uporabnik"'];
        for (const l of state.logs) {
            lines.push(`"${l.timestamp}";"${l.changeType}";"${l.sku}";"${(l.itemName || '').replace(/"/g, '""')}";${l.changeAmount};${l.resultingQty};"${(l.shelf || '').replace(/"/g, '""')}";"${(l.note || '').replace(/"/g, '""')}";"${l.userName || l.deviceId || ''}"`);
        }
        const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = `premiki-skladisce-${new Date().toISOString().slice(0, 10)}.csv`;
        a.click();
        URL.revokeObjectURL(a.href);
    }

    function renderPremikiRowsOnly() {
        const tbody = document.getElementById('logsTableBody');
        if (!tbody) return;
        const q = state.logsQuery.trim().toLowerCase();
        const rows = state.logs.filter((l) => {
            if (state.logsType !== 'all' && l.changeType !== state.logsType) return false;
            if (!q) return true;
            return l.sku.toLowerCase().includes(q) || (l.itemName || '').toLowerCase().includes(q) || (l.note || '').toLowerCase().includes(q) || (l.shelf || '').toLowerCase().includes(q);
        });
        if (rows.length === 0) {
            tbody.innerHTML = `<tr><td colspan="6" class="muted">Ni zabeleženih premikov.</td></tr>`;
            return;
        }
        tbody.innerHTML = rows.map((l) => {
            const delta = Number(l.changeAmount || 0);
            const sign = delta > 0 ? `+${delta}` : String(delta);
            const kindClass = l.changeType === 'out' || l.changeType === 'delete' ? 'danger' : (l.changeType === 'adjust' ? 'warn' : 'ok');
            return `
                <tr>
                    <td class="muted">${esc(fmtDateTime(l.timestamp))}</td>
                    <td><span class="pill ${kindClass}">${esc(l.changeType)}</span></td>
                    <td><div class="sku-code">${esc(l.sku)}</div><div>${esc(l.itemName)}</div></td>
                    <td><strong>${esc(sign)}</strong> → ${l.resultingQty}</td>
                    <td>${esc(l.note)}${l.shelf ? ` <span class="muted">(${esc(l.shelf)})</span>` : ''}</td>
                    <td class="muted">${esc(l.userName || l.deviceId || '—')}</td>
                </tr>
            `;
        }).join('');
    }

    function renderPremikiTab(container) {
        container.innerHTML = `
            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">Dnevnik premikov</h2>
                    <div class="row-gap">
                        <button type="button" class="btn btn-sm" id="btnLogsCsv">Izvoz CSV</button>
                        <button type="button" class="btn btn-sm" id="btnReloadLogs">Osveži</button>
                    </div>
                </div>
                <div class="row-gap" style="margin-bottom:12px;">
                    <select id="logsTypeSelect" style="max-width:190px;">
                        <option value="all" ${state.logsType === 'all' ? 'selected' : ''}>Vsi tipi</option>
                        <option value="out" ${state.logsType === 'out' ? 'selected' : ''}>Izdaja (out)</option>
                        <option value="in" ${state.logsType === 'in' ? 'selected' : ''}>Prevzem (in)</option>
                        <option value="adjust" ${state.logsType === 'adjust' ? 'selected' : ''}>Inventura (adjust)</option>
                        <option value="move" ${state.logsType === 'move' ? 'selected' : ''}>Premik (move)</option>
                    </select>
                    <input id="logsSearchInput" type="text" value="${esc(state.logsQuery)}" placeholder="Filtriraj po SKU, imenu ali opombi..." style="flex:1;min-width:200px;">
                </div>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr><th>Čas</th><th>Tip</th><th>Šifra / Artikel</th><th>Sprememba</th><th>Opomba</th><th>Vir / Uporabnik</th></tr>
                        </thead>
                        <tbody id="logsTableBody"></tbody>
                    </table>
                </div>
            </div>
        `;
        renderPremikiRowsOnly();

        document.getElementById('btnLogsCsv')?.addEventListener('click', exportLogsCsv);
        document.getElementById('btnReloadLogs')?.addEventListener('click', async () => {
            await loadLogs();
            renderPremikiRowsOnly();
        });
        document.getElementById('logsTypeSelect')?.addEventListener('change', async (e) => {
            state.logsType = e.target.value;
            await loadLogs();
            renderPremikiRowsOnly();
        });
        const lInp = document.getElementById('logsSearchInput');
        lInp?.addEventListener('input', () => {
            state.logsQuery = lInp.value;
            renderPremikiRowsOnly();
        });
        lInp?.addEventListener('keydown', async (e) => {
            if (e.key === 'Enter') {
                await loadLogs();
                renderPremikiRowsOnly();
            }
        });
    }

    // --- TAB 7: UPORABNIKI & SINHRO ---
    function openResetPasswordModal(userId, username) {
        openModal({
            title: `Ponastavi geslo za ${username}`,
            small: true,
            bodyHtml: `
                <form id="resetPwForm">
                    <div class="field">
                        <label for="rpNewPw">Novo geslo (najmanj 8 znakov)</label>
                        <input id="rpNewPw" type="password" required minlength="8" autocomplete="new-password">
                    </div>
                    <div class="field">
                        <label for="rpNewPw2">Ponovi geslo</label>
                        <input id="rpNewPw2" type="password" required minlength="8" autocomplete="new-password">
                    </div>
                    <div class="row-gap" style="justify-content:flex-end;">
                        <button type="button" class="btn" id="btnRpCancel">Prekliči</button>
                        <button type="submit" class="btn btn-primary">Shrani geslo</button>
                    </div>
                </form>
            `,
            onMount: () => {
                document.getElementById('btnRpCancel')?.addEventListener('click', closeModal);
                document.getElementById('rpNewPw')?.focus();
                document.getElementById('resetPwForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const pw = document.getElementById('rpNewPw').value;
                    const pw2 = document.getElementById('rpNewPw2').value;
                    if (pw !== pw2) {
                        showToast('Gesli se ne ujemata.', 'err');
                        return;
                    }
                    try {
                        await api('admin_update_user', { method: 'POST', body: { userId, newPassword: pw } });
                        showToast(`Geslo za ${username} ponastavljeno.`);
                        closeModal();
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });
            },
        });
    }

    function openWipeDatabaseModal() {
        openModal({
            title: '⚠️ Izbriši celotno bazo?',
            subtitle: 'Strežnik in vse povezane naprave',
            small: true,
            bodyHtml: `
                <form id="wipeDbForm">
                    <div class="error-box" style="margin-bottom:12px;">
                        To nepovratno izbriše <strong>vse artikle, zaloge na regalih, črtne kode, zgodovino premikov, mešane škatle, dopolnitve in prevzeme</strong> na strežniku ter samodejno na vseh Android napravah ob naslednji sinhronizaciji. Uporabniški računi in skladišča ostanejo.
                    </div>
                    <div id="wipeDbErr" class="error-box" hidden style="margin-bottom:10px;"></div>
                    <div class="field">
                        <label for="wipeAdminPassword">Za potrditev vnesi geslo skrbnika (@${esc(state.user?.username || 'admin')})</label>
                        <input id="wipeAdminPassword" type="password" autocomplete="current-password" required placeholder="Geslo skrbnika">
                    </div>
                    <div class="row-gap" style="justify-content:flex-end;">
                        <button type="button" class="btn" id="btnWipeCancel">Prekliči</button>
                        <button type="submit" class="btn btn-danger" id="btnWipeSubmit">Izbriši celotno bazo</button>
                    </div>
                </form>
            `,
            onMount: () => {
                document.getElementById('btnWipeCancel')?.addEventListener('click', closeModal);
                document.getElementById('wipeAdminPassword')?.focus();
                document.getElementById('wipeDbForm')?.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    const errEl = document.getElementById('wipeDbErr');
                    const btn = document.getElementById('btnWipeSubmit');
                    const password = document.getElementById('wipeAdminPassword').value;
                    if (!password) return;
                    if (errEl) {
                        errEl.textContent = '';
                        errEl.hidden = true;
                    }
                    if (btn) btn.disabled = true;
                    try {
                        const res = await api('admin_wipe_database', { method: 'POST', body: { password } });
                        state.auditMap = {};
                        state.auditNote = '';
                        clearAuditDraft();
                        state.dispatchCart = [];
                        if (res.syncMeta) state.syncMeta = res.syncMeta;
                        await Promise.all([loadInventory(), loadDashboard(), loadLogs(), loadPoliceData()]);
                        closeModal();
                        updateTopBarMeta();
                        renderTabContent();
                        showToast('Celotna baza je bila uspešno izbrisana.');
                    } catch (err) {
                        if (errEl) {
                            errEl.textContent = err.message || 'Napačno geslo ali napaka strežnika.';
                            errEl.hidden = false;
                        }
                        if (btn) btn.disabled = false;
                    }
                });
            },
        });
    }

    function renderUporabnikiTab(container) {
        const isAdmin = state.user?.role === 'admin';
        const sec = state.securityLog || { events: [], failedLast24h: 0, activeTokensCount: 0 };

        const adminHtml = isAdmin ? `
            <div class="grid-2">
                <div class="card">
                    <h2 class="card-title" style="margin-bottom:12px;">Dodaj novega uporabnika</h2>
                    <form id="createUserForm">
                        <div class="form-grid-2">
                            <div class="field">
                                <label for="cuUser">Uporabniško ime</label>
                                <input id="cuUser" type="text" required minlength="3" maxlength="32" placeholder="npr. janja">
                            </div>
                            <div class="field">
                                <label for="cuDisplay">Ime in priimek</label>
                                <input id="cuDisplay" type="text" placeholder="Janja Novak">
                            </div>
                        </div>
                        <div class="form-grid-2">
                            <div class="field">
                                <label for="cuRole">Vloga</label>
                                <select id="cuRole">
                                    <option value="staff">Osebje / Skladiščnik</option>
                                    <option value="admin">Skrbnik (Polni dostop)</option>
                                </select>
                            </div>
                            <div class="field">
                                <label for="cuPass">Začetno geslo (min 8 zn.)</label>
                                <input id="cuPass" type="password" required minlength="8">
                            </div>
                        </div>
                        <button class="btn btn-primary" type="submit">Ustvari uporabnika</button>
                    </form>
                </div>

                <div class="card">
                    <h2 class="card-title" style="margin-bottom:12px;">Varnostna kopija (JSON)</h2>
                    <p class="muted" style="margin-top:0;">Izvoz ali uvoz celotne sinhronizacijske baze (JSON).</p>
                    <div class="row-gap" style="margin-bottom:12px;">
                        <a class="btn" href="api.php?action=backup_download&amp;download=1">Prenesi JSON kopijo</a>
                    </div>
                    <div class="field">
                        <label for="backupFileInput">Uvozi JSON varnostno kopijo (LWW spojitev)</label>
                        <input id="backupFileInput" type="file" accept=".json,application/json">
                    </div>
                </div>
            </div>

            <div class="card">
                <h2 class="card-title" style="margin-bottom:12px;">Uporabniki (${state.adminUsers.length})</h2>
                <div class="table-wrap">
                    <table>
                        <thead><tr><th>Uporabnik</th><th>Vloga</th><th>Status</th><th>Zadnja prijava</th><th>Akcije</th></tr></thead>
                        <tbody>
                            ${state.adminUsers.map((u) => `
                                <tr>
                                    <td><strong>${esc(u.displayName)}</strong><div class="muted">@${esc(u.username)}</div></td>
                                    <td><span class="pill info">${u.role === 'admin' ? 'Skrbnik' : 'Osebje'}</span></td>
                                    <td><span class="pill ${u.isActive ? 'ok' : 'danger'}">${u.isActive ? 'Aktiven' : 'Onemogočen'}</span></td>
                                    <td class="muted">${esc(fmtDateTime(u.lastLoginAt))}</td>
                                    <td class="row-gap">
                                        <button type="button" class="btn btn-sm" data-act="pw-reset" data-id="${u.id}" data-name="${esc(u.username)}">Geslo</button>
                                        ${u.id !== state.user.id ? `<button type="button" class="btn btn-sm ${u.isActive ? 'btn-danger' : 'btn-success'}" data-act="toggle-user" data-id="${u.id}" data-active="${u.isActive ? '0' : '1'}">${u.isActive ? 'Onemogoči' : 'Aktiviraj'}</button>` : ''}
                                    </td>
                                </tr>
                            `).join('')}
                        </tbody>
                    </table>
                </div>
            </div>

            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">Mobilni žetoni naprav (Android APK) (${state.adminTokens.length})</h2>
                    <button type="button" class="btn btn-danger btn-sm" id="btnRevokeAllTokens">Prekliči vse žetone</button>
                </div>
                <div class="table-wrap">
                    <table>
                        <thead><tr><th>Naprava</th><th>Uporabnik</th><th>Zadnji stik</th><th>Status</th><th></th></tr></thead>
                        <tbody>
                            ${state.adminTokens.length === 0
                                ? `<tr><td colspan="5" class="muted">Nobena mobilna naprava še ni povezana.</td></tr>`
                                : state.adminTokens.map((t) => `
                                    <tr>
                                        <td><strong>${esc(t.deviceName || 'Android')}</strong><div class="muted">ID: ${esc(t.deviceId || '—')}</div></td>
                                        <td>@${esc(t.username)}</td>
                                        <td class="muted">${esc(fmtDateTime(t.lastUsedAt || t.createdAt))}</td>
                                        <td><span class="pill ${t.revoked ? 'danger' : 'ok'}">${t.revoked ? 'Preklican' : 'Aktiven'}</span></td>
                                        <td>${!t.revoked ? `<button type="button" class="btn btn-danger btn-sm" data-act="revoke-tok" data-id="${t.id}">Prekliči</button>` : ''}</td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>
            </div>

            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">Varnostni dnevnik prijav</h2>
                    <span class="pill ${sec.failedLast24h > 0 ? 'warn' : 'ok'}">Neuspešnih (24h): ${sec.failedLast24h}</span>
                </div>
                <div class="table-wrap" style="max-height:280px;overflow-y:auto;">
                    <table>
                        <thead><tr><th>Čas</th><th>Uporabnik</th><th>IP naslov</th><th>Izid</th></tr></thead>
                        <tbody>
                            ${sec.events.length === 0
                                ? '<tr><td colspan="4" class="muted">Ni zabeleženih prijav.</td></tr>'
                                : sec.events.map((ev) => `
                                    <tr>
                                        <td class="muted">${esc(fmtDateTime(ev.timestamp))}</td>
                                        <td><strong>${esc(ev.username)}</strong></td>
                                        <td class="sku-code">${esc(ev.ipAddress)}</td>
                                        <td><span class="pill ${ev.success ? 'ok' : 'danger'}">${ev.success ? 'Uspešno' : 'Spodletelo'}</span></td>
                                    </tr>
                                `).join('')}
                        </tbody>
                    </table>
                </div>
            </div>
            <div class="card" style="border:1px solid rgba(239,68,68,.45);">
                <div class="card-head">
                    <div>
                        <h2 class="card-title" style="color:var(--danger);margin-bottom:4px;">⚠️ Brisanje celotne baze (Strežnik &amp; naprave)</h2>
                        <p class="muted" style="margin:0;">Nepovratno izbriše vse artikle, zaloge, črtne kode, dnevnike premikov, mešane škatle, dopolnitve in prevzeme ter jih ob naslednji sinhronizaciji izbriše tudi iz povezanih telefonov. Uporabniki in skladišča ostanejo.</p>
                    </div>
                    <button type="button" class="btn btn-danger" id="btnOpenWipeDbModal">Izbriši celotno bazo...</button>
                </div>
            </div>
        ` : '';

        const relInfo = state.appRelease;
        const rel = relInfo && relInfo.hasRelease ? relInfo.release : null;
        const otaCardHtml = `
            <div class="card">
                <div class="card-head">
                    <h2 class="card-title">📱 Android aplikacija &amp; OTA posodobitve</h2>
                    ${rel ? `<span class="pill ok">Najnovejša: v${esc(rel.versionName)} (${rel.versionCode})</span>` : '<span class="pill warn">Ni objavljenega APK</span>'}
                </div>
                ${rel ? `
                    <div class="row-gap" style="justify-content:space-between;margin-bottom:10px;">
                        <div>
                            <div><strong>${esc(rel.fileName)}</strong> · ${(rel.sizeBytes / 1048576).toFixed(1)} MB${rel.mandatory ? ' · <span class="pill danger">Obvezna</span>' : ''}</div>
                            <div class="muted">Objavljeno: ${esc(fmtDateTime(rel.uploadedAt))} · SHA-256: <code>${esc(String(rel.sha256 || '').slice(0, 16))}…</code></div>
                            ${rel.changelog ? `<div style="margin-top:4px;">${esc(rel.changelog)}</div>` : ''}
                        </div>
                        <div class="row-gap">
                            <a class="btn btn-primary btn-sm" href="api.php?action=app_update_download">Prenesi APK</a>
                            ${isAdmin ? '<button type="button" class="btn btn-danger btn-sm" id="btnDeleteRelease">Odstrani APK</button>' : ''}
                        </div>
                    </div>
                ` : '<p class="muted" style="margin-top:0;">Na strežniku še ni naloženega APK paketa za samodejno posodabljanje telefonov.</p>'}
                ${isAdmin ? `
                    <form id="otaUploadForm" style="border-top:1px solid var(--border);padding-top:12px;margin-top:8px;">
                        <div class="muted" style="font-weight:700;margin-bottom:8px;">Objavi novo različico Skladisce.apk (največ 64 MB)</div>
                        <div class="form-grid-2">
                            <div class="field">
                                <label for="otaVerCode">Version Code (celo število)</label>
                                <input id="otaVerCode" type="number" min="1" required value="${rel ? (Number(rel.versionCode) + 1) : 3}">
                            </div>
                            <div class="field">
                                <label for="otaVerName">Version Name (npr. 2.1.0)</label>
                                <input id="otaVerName" type="text" required value="2.1.0" maxlength="40">
                            </div>
                        </div>
                        <div class="field">
                            <label for="otaChangelog">Opis novosti</label>
                            <input id="otaChangelog" type="text" placeholder="npr. Podpora za samodejne posodobitve in manjši APK">
                        </div>
                        <div class="row-gap" style="justify-content:space-between;margin-bottom:8px;">
                            <input id="otaApkFile" type="file" accept=".apk,application/vnd.android.package-archive" required style="flex:1;min-width:200px;">
                            <label class="row-gap muted" style="cursor:pointer;">
                                <input type="checkbox" id="otaMandatory" style="width:auto;"> Obvezna posodobitev
                            </label>
                        </div>
                        <div id="otaUpProgWrap" hidden style="margin-bottom:8px;">
                            <div class="muted" id="otaUpProgText">Nalagam APK...</div>
                            <div class="progress-track"><div class="progress-fill" id="otaUpProgFill" style="width:0%"></div></div>
                        </div>
                        <button type="submit" class="btn btn-success btn-sm" id="btnOtaUpload">Objavi OTA različico</button>
                    </form>
                ` : ''}
            </div>
        `;

        container.innerHTML = `
            <div class="card">
                <h2 class="card-title" style="margin-bottom:12px;">Moj račun (${esc(state.user.displayName)} · @${esc(state.user.username)})</h2>
                <form id="changePwForm" class="row-gap" style="align-items:flex-end;">
                    <div class="field" style="flex:1;min-width:170px;margin-bottom:0;">
                        <label for="curPw">Trenutno geslo</label>
                        <input id="curPw" type="password" required>
                    </div>
                    <div class="field" style="flex:1;min-width:170px;margin-bottom:0;">
                        <label for="newPw">Novo geslo (min 8 zn.)</label>
                        <input id="newPw" type="password" required minlength="8">
                    </div>
                    <button type="submit" class="btn btn-primary">Posodobi moje geslo</button>
                </form>
            </div>
            ${otaCardHtml}
            ${adminHtml}
        `;

        document.getElementById('changePwForm')?.addEventListener('submit', async (e) => {
            e.preventDefault();
            try {
                await api('change_password', {
                    method: 'POST',
                    body: { currentPassword: document.getElementById('curPw').value, newPassword: document.getElementById('newPw').value },
                });
                document.getElementById('curPw').value = '';
                document.getElementById('newPw').value = '';
                showToast('Tvoje geslo je posodobljeno.');
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('createUserForm')?.addEventListener('submit', async (e) => {
            e.preventDefault();
            try {
                await api('admin_create_user', {
                    method: 'POST',
                    body: {
                        username: document.getElementById('cuUser').value.trim(),
                        displayName: document.getElementById('cuDisplay').value.trim(),
                        role: document.getElementById('cuRole').value,
                        password: document.getElementById('cuPass').value,
                    },
                });
                await loadAdminUsers();
                showToast('Uporabnik ustvarjen.');
                renderTabContent();
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('btnOpenWipeDbModal')?.addEventListener('click', openWipeDatabaseModal);

        document.getElementById('btnRevokeAllTokens')?.addEventListener('click', () => {
            openConfirmModal({
                title: 'Prekliči vse mobilne žetone?',
                message: 'Vse naprave Android se bodo morale ponovno prijaviti ob naslednji sinhronizaciji.',
                confirmLabel: 'Prekliči vse',
                danger: true,
                onConfirm: async () => {
                    const res = await api('admin_revoke_all_tokens', { method: 'POST', body: {} });
                    await loadAdminUsers();
                    showToast(`Preklicanih ${res.revokedCount} žetonov.`);
                    renderTabContent();
                },
            });
        });

        container.querySelectorAll('[data-act="toggle-user"]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                try {
                    await api('admin_update_user', { method: 'POST', body: { userId: Number(btn.dataset.id), isActive: btn.dataset.active === '1' } });
                    await loadAdminUsers();
                    showToast('Status uporabnika posodobljen.');
                    renderTabContent();
                } catch (err) {
                    showToast(err.message, 'err');
                }
            });
        });
        container.querySelectorAll('[data-act="pw-reset"]').forEach((btn) => {
            btn.addEventListener('click', () => openResetPasswordModal(Number(btn.dataset.id), btn.dataset.name));
        });
        container.querySelectorAll('[data-act="revoke-tok"]').forEach((btn) => {
            btn.addEventListener('click', async () => {
                try {
                    await api('admin_revoke_token', { method: 'POST', body: { tokenId: Number(btn.dataset.id) } });
                    await loadAdminUsers();
                    showToast('Dostop napravi preklican.');
                    renderTabContent();
                } catch (err) {
                    showToast(err.message, 'err');
                }
            });
        });

        document.getElementById('backupFileInput')?.addEventListener('change', async (e) => {
            const file = e.target.files?.[0];
            if (!file) return;
            try {
                const parsed = JSON.parse(await file.text());
                const res = await api('admin_import_backup', { method: 'POST', body: parsed });
                await refreshActiveData();
                updateTopBarMeta();
                showToast(`Uvoz uspel (+${res.mergeStats.addedArticles} artiklov, ${res.mergeStats.updatedRecords} zapisov).`);
                renderTabContent();
            } catch (err) {
                showToast(err.message || 'Neveljaven JSON.', 'err');
            }
        });

        document.getElementById('btnDeleteRelease')?.addEventListener('click', () => {
            openConfirmModal({
                title: 'Odstrani objavljeni APK?',
                message: 'Telefoni ne bodo več prejemali te OTA posodobitve, dokler ne naložiš nove različice.',
                confirmLabel: 'Odstrani',
                danger: true,
                onConfirm: async () => {
                    await api('admin_delete_release', { method: 'POST', body: {} });
                    await loadAppRelease();
                    showToast('Objavljeni APK odstranjen.');
                    renderTabContent();
                },
            });
        });

        document.getElementById('otaUploadForm')?.addEventListener('submit', (e) => {
            e.preventDefault();
            const file = document.getElementById('otaApkFile')?.files?.[0];
            if (!file) return;
            const btn = document.getElementById('btnOtaUpload');
            const pWrap = document.getElementById('otaUpProgWrap');
            const pTxt = document.getElementById('otaUpProgText');
            const pFill = document.getElementById('otaUpProgFill');
            if (btn) btn.disabled = true;
            if (pWrap) pWrap.hidden = false;

            const fd = new FormData();
            fd.append('apk', file);
            fd.append('versionCode', document.getElementById('otaVerCode').value.trim());
            fd.append('versionName', document.getElementById('otaVerName').value.trim());
            fd.append('changelog', document.getElementById('otaChangelog').value.trim());
            fd.append('mandatory', document.getElementById('otaMandatory').checked ? '1' : '0');

            const xhr = new XMLHttpRequest();
            xhr.open('POST', 'api.php?action=admin_upload_release', true);
            xhr.withCredentials = true;
            if (state.csrfToken) xhr.setRequestHeader('X-CSRF-Token', state.csrfToken);
            xhr.upload.onprogress = (ev) => {
                if (ev.lengthComputable && pFill && pTxt) {
                    const pct = Math.round((ev.loaded / ev.total) * 100);
                    pFill.style.width = `${pct}%`;
                    pTxt.textContent = `Prenašam APK na strežnik: ${pct}%`;
                }
            };
            xhr.onload = async () => {
                if (btn) btn.disabled = false;
                let parsed = {};
                try { parsed = JSON.parse(xhr.responseText); } catch { /* ignore */ }
                if (xhr.status >= 200 && xhr.status < 300 && parsed.ok !== false) {
                    await loadAppRelease();
                    showToast(`APK v${parsed.release?.versionName || ''} uspešno objavljen za OTA.`);
                    renderTabContent();
                } else {
                    if (pWrap) pWrap.hidden = true;
                    showToast(parsed.error || `Napaka nalaganja (${xhr.status}).`, 'err');
                }
            };
            xhr.onerror = () => {
                if (btn) btn.disabled = false;
                if (pWrap) pWrap.hidden = true;
                showToast('Omrežna napaka med nalaganjem APK.', 'err');
            };
            xhr.send(fd);
        });
    }

    // --- PAKET C: VIZUALNI ZEMLJEVID REGALOV (A/0/0-Z/5/5) ---
    function parseGridShelfCode(raw) {
        if (window.SkladisceShelfQrPdf) {
            const parsed = window.SkladisceShelfQrPdf.parseShelfCode(raw);
            if (parsed) return parsed;
        }
        const cleaned = String(raw || '')
            .trim()
            .replace(/^(?:REGAL|LOC|SHELF|SKLADISCE:LOC):/i, '')
            .trim()
            .toUpperCase();
        const m = /^([A-Z])\/([0-5])\/([0-5])$/.exec(cleaned);
        if (!m) return null;
        const letter = m[1];
        const rack = Number(m[2]);
        const shelf = Number(m[3]);
        return { letter, rack, shelf, rackKey: `${letter}/${rack}`, code: cleaned };
    }

    function buildWebRackMapModel(searchQuery = '') {
        const helper = window.SkladisceShelfQrPdf;
        const layout = helper ? helper.sanitizeLayout(state.shelfQrLayout) : (state.shelfQrLayout || { racks: {} });
        const q = String(searchQuery || '').trim().toLowerCase();

        const gridStock = {};
        const maxObservedByRack = {};
        const otherStock = {};

        for (const it of state.items) {
            for (const b of it.breakdown || []) {
                for (const loc of b.locations || []) {
                    if (loc.boxId || !loc.count || loc.count <= 0) continue;
                    const entry = {
                        stockId: loc.stockId || `${it.sku}_b${b.boxNum}_${loc.name}`,
                        sku: it.sku,
                        name: it.name,
                        boxNum: b.boxNum,
                        boxTotal: it.boxTotal || 1,
                        count: Number(loc.count) || 0,
                        warehouse: loc.warehouse || it.primaryWarehouse || 'zgornje',
                        isLowStock: !!it.isLowStock,
                        hasIncomplete: !!it.hasIncomplete,
                        barcodes: it.barcodes || [],
                    };
                    const parsed = parseGridShelfCode(loc.name);
                    if (parsed) {
                        if (!gridStock[parsed.code]) gridStock[parsed.code] = [];
                        gridStock[parsed.code].push(entry);
                        maxObservedByRack[parsed.rackKey] = Math.max(maxObservedByRack[parsed.rackKey] || 0, parsed.shelf + 1);
                    } else {
                        const otherName = String(loc.name || '').trim() || 'Brez lokacije';
                        if (!otherStock[otherName]) otherStock[otherName] = [];
                        otherStock[otherName].push(entry);
                    }
                }
            }
        }

        function cellMatches(code, entries) {
            if (!q) return false;
            if (code.toLowerCase().includes(q)) return true;
            return entries.some((e) =>
                e.sku.toLowerCase().includes(q) ||
                e.name.toLowerCase().includes(q) ||
                e.barcodes.some((bc) => String(bc.barcode).toLowerCase().includes(q))
            );
        }

        function cellStatus(entries, totalBoxes) {
            if (totalBoxes <= 0) return 'empty';
            return entries.some((e) => e.isLowStock || e.hasIncomplete) ? 'attention' : 'ok';
        }

        const letters = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('');
        const allRackKeys = new Set([
            ...Object.keys(layout.racks || {}),
            ...Object.keys(maxObservedByRack),
        ]);

        const rows = [];
        const allCellsByCode = {};
        let totalGridShelves = 0;
        let occupiedGridShelves = 0;
        let totalMappedBoxes = 0;
        let attentionShelvesCount = 0;
        let matchedShelvesCount = 0;

        for (const letter of letters) {
            const racks = [];
            for (let rack = 0; rack <= 5; rack++) {
                const rackKey = `${letter}/${rack}`;
                if (!allRackKeys.has(rackKey)) continue;
                const count = Math.min(6, Math.max(Number(layout.racks?.[rackKey]) || 0, maxObservedByRack[rackKey] || 0));
                if (count <= 0) continue;

                const shelvesTopDown = [];
                let rackOccupied = 0;
                let rackBoxes = 0;

                for (let shelf = count - 1; shelf >= 0; shelf--) {
                    const code = `${letter}/${rack}/${shelf}`;
                    const entries = (gridStock[code] || []).slice().sort((a, b) =>
                        a.name.localeCompare(b.name, 'sl') || a.sku.localeCompare(b.sku) || a.boxNum - b.boxNum
                    );
                    const totalBoxes = entries.reduce((s, e) => s + e.count, 0);
                    const status = cellStatus(entries, totalBoxes);
                    const matches = cellMatches(code, entries);

                    totalGridShelves++;
                    if (totalBoxes > 0) {
                        occupiedGridShelves++;
                        rackOccupied++;
                    }
                    totalMappedBoxes += totalBoxes;
                    rackBoxes += totalBoxes;
                    if (status === 'attention') attentionShelvesCount++;
                    if (matches) matchedShelvesCount++;

                    const cell = { code, letter, rack, shelf, entries, totalBoxes, status, matches };
                    shelvesTopDown.push(cell);
                    allCellsByCode[code] = cell;
                }

                racks.push({ letter, rack, rackKey, shelvesTopDown, occupiedCount: rackOccupied, totalBoxes: rackBoxes });
            }

            if (racks.length > 0) {
                const flat = racks.flatMap((r) => r.shelvesTopDown);
                rows.push({
                    letter,
                    racks,
                    totalShelves: flat.length,
                    occupiedShelves: flat.filter((c) => c.totalBoxes > 0).length,
                    totalBoxes: flat.reduce((s, c) => s + c.totalBoxes, 0),
                    attentionCount: flat.filter((c) => c.status === 'attention').length,
                    matchedCount: flat.filter((c) => c.matches).length,
                });
            }
        }

        const otherLocations = Object.keys(otherStock)
            .sort((a, b) => a.localeCompare(b, 'sl'))
            .map((name) => {
                const entries = otherStock[name].slice().sort((a, b) =>
                    a.name.localeCompare(b.name, 'sl') || a.sku.localeCompare(b.sku) || a.boxNum - b.boxNum
                );
                const totalBoxes = entries.reduce((s, e) => s + e.count, 0);
                const status = cellStatus(entries, totalBoxes);
                const matches = cellMatches(name, entries);
                if (matches) matchedShelvesCount++;
                totalMappedBoxes += totalBoxes;
                const cell = { code: name, letter: null, rack: null, shelf: null, entries, totalBoxes, status, matches };
                allCellsByCode[name] = cell;
                return cell;
            });

        return {
            rows,
            otherLocations,
            allCellsByCode,
            totalGridShelves,
            occupiedGridShelves,
            totalMappedBoxes,
            attentionShelvesCount,
            matchedShelvesCount,
        };
    }

    function openShelfDetailModal(shelfCode) {
        const model = buildWebRackMapModel('');
        const parsed = parseGridShelfCode(shelfCode);
        const lookupCode = parsed ? parsed.code : String(shelfCode || '').trim();
        const cell = model.allCellsByCode[lookupCode] || {
            code: lookupCode,
            entries: [],
            totalBoxes: 0,
            status: 'empty',
        };
        const firstWh = state.warehouses[0]?.id || 'spodnje';

        openModal({
            title: `Polica ${cell.code}`,
            subtitle: cell.totalBoxes > 0
                ? `${cell.entries.length} pozicij · Skupaj ${cell.totalBoxes} škatel`
                : 'Polica je trenutno prazna',
            bodyHtml: `
                ${cell.entries.length === 0
                    ? `<p class="muted" style="margin-top:0;">Na tej polici trenutno ni knjižene zaloge.</p>`
                    : `
                        <div class="table-wrap" style="margin-bottom:12px;">
                            <table>
                                <thead><tr><th>Artikel</th><th>Škatla</th><th>Količina</th><th></th></tr></thead>
                                <tbody id="shelfModalTbody">
                                    ${cell.entries.map((e) => `
                                        <tr>
                                            <td>
                                                <div class="sku-code">${esc(e.sku)}</div>
                                                <div><strong>${esc(e.name)}</strong></div>
                                                ${(e.isLowStock || e.hasIncomplete) ? '<span class="pill warn">Nizka / nepopoln</span>' : ''}
                                            </td>
                                            <td>${e.boxNum}/${e.boxTotal}</td>
                                            <td><strong>${e.count}</strong></td>
                                            <td>
                                                <div class="row-gap" style="flex-wrap:nowrap;gap:4px;">
                                                    <button type="button" class="btn btn-sm btn-danger" data-sm-adj="-1" data-sid="${esc(e.stockId)}">−1</button>
                                                    <button type="button" class="btn btn-sm btn-success" data-sm-adj="1" data-sid="${esc(e.stockId)}">+1</button>
                                                    <button type="button" class="btn btn-sm" data-sm-open="${esc(e.sku)}">Odpri</button>
                                                </div>
                                            </td>
                                        </tr>
                                    `).join('')}
                                </tbody>
                            </table>
                        </div>
                    `}
                <form id="shelfAddStockForm" class="card" style="padding:12px;margin-bottom:0;">
                    <h4 style="margin:0 0 8px;">+ Dodaj zalogo neposredno na ${esc(cell.code)}</h4>
                    <div class="row-gap">
                        <select id="smAddSku" style="flex:1;min-width:190px;" ${state.items.length === 0 ? 'disabled' : ''}>
                            ${state.items.map((it) => `<option value="${esc(it.sku)}">${esc(it.sku)} — ${esc(it.name)}</option>`).join('')}
                        </select>
                        <input id="smAddBox" type="number" min="1" value="1" style="max-width:74px;" title="Škatla">
                        <input id="smAddQty" type="number" min="1" value="1" style="max-width:74px;" title="Količina">
                        <button type="submit" class="btn btn-primary btn-sm" ${state.items.length === 0 ? 'disabled' : ''}>Dodaj</button>
                    </div>
                </form>
            `,
            footHtml: `
                <button type="button" class="btn" id="btnShelfOpenInv">🔍 Odpri v Zalogi</button>
                <button type="button" class="btn btn-success" id="btnShelfStartAudit">📋 Inventura te police</button>
            `,
            onMount: () => {
                document.getElementById('shelfModalTbody')?.addEventListener('click', async (ev) => {
                    const adj = ev.target.closest('button[data-sm-adj]');
                    if (adj) {
                        adj.disabled = true;
                        try {
                            await api('stock_adjust', {
                                method: 'POST',
                                body: { stockId: adj.dataset.sid, delta: Number(adj.dataset.smAdj), note: `Polica ${cell.code}` },
                            });
                            await refreshActiveData();
                            updateTopBarMeta();
                            renderTabContent();
                            openShelfDetailModal(cell.code);
                        } catch (err) {
                            adj.disabled = false;
                            showToast(err.message, 'err');
                        }
                        return;
                    }
                    const openBtn = ev.target.closest('button[data-sm-open]');
                    if (openBtn) {
                        openArticleDetailModal(openBtn.dataset.smOpen);
                    }
                });

                document.getElementById('shelfAddStockForm')?.addEventListener('submit', async (ev) => {
                    ev.preventDefault();
                    const sku = document.getElementById('smAddSku')?.value;
                    if (!sku) return;
                    const art = state.items.find((i) => i.sku === sku);
                    try {
                        await api('stock_adjust', {
                            method: 'POST',
                            body: {
                                sku,
                                boxNum: Math.max(1, parseInt(document.getElementById('smAddBox').value, 10) || 1),
                                shelf: cell.code,
                                warehouse: art?.primaryWarehouse || firstWh,
                                delta: Math.max(1, parseInt(document.getElementById('smAddQty').value, 10) || 1),
                                note: `Dodano na polico ${cell.code} (zemljevid)`,
                            },
                        });
                        await refreshActiveData();
                        updateTopBarMeta();
                        showToast(`Zaloga dodana na ${cell.code}.`);
                        renderTabContent();
                        openShelfDetailModal(cell.code);
                    } catch (err) {
                        showToast(err.message, 'err');
                    }
                });

                document.getElementById('btnShelfOpenInv')?.addEventListener('click', () => {
                    state.invQuery = cell.code;
                    state.invChipFilter = 'all';
                    state.invWhFilter = 'all';
                    closeModal();
                    switchTab('zaloga');
                });

                document.getElementById('btnShelfStartAudit')?.addEventListener('click', () => {
                    state.auditShelfFilter = cell.code;
                    saveAuditDraft();
                    closeModal();
                    switchTab('inventura');
                });
            },
        });
    }

    function renderZemljevidTab(container) {
        const model = buildWebRackMapModel(state.mapQuery);
        const validKeys = [
            ...model.rows.map((r) => r.letter),
            ...(model.otherLocations.length > 0 ? ['OTHER'] : []),
            'ALL',
        ];
        if (!state.mapRowLetter || !validKeys.includes(state.mapRowLetter)) {
            state.mapRowLetter = model.rows.find((r) => r.occupiedShelves > 0)?.letter
                || model.rows[0]?.letter
                || (model.otherLocations.length > 0 ? 'OTHER' : 'ALL');
        }

        const occPct = model.totalGridShelves > 0
            ? Math.round((model.occupiedGridShelves / model.totalGridShelves) * 100)
            : 0;
        const hasSearch = state.mapQuery.trim().length > 0;

        function cellPassesFilter(cell) {
            if (state.mapFilter === 'occupied') return cell.totalBoxes > 0;
            if (state.mapFilter === 'empty') return cell.totalBoxes === 0;
            if (state.mapFilter === 'attention') return cell.status === 'attention';
            return true;
        }

        const rowsToShow = state.mapRowLetter === 'ALL'
            ? model.rows
            : model.rows.filter((r) => r.letter === state.mapRowLetter);

        const renderCellBtn = (cell) => {
            if (!cellPassesFilter(cell)) {
                return `<div class="map-shelf-cell dimmed"><div class="map-shelf-top"><span>${esc(cell.code)}</span><span>·</span></div></div>`;
            }
            const statusCls = cell.status === 'attention' ? 'attention' : (cell.totalBoxes > 0 ? 'occupied' : 'empty');
            const matchCls = cell.matches ? 'matched' : '';
            const dimCls = (hasSearch && !cell.matches) ? 'dimmed' : '';
            const preview = cell.entries.length > 0
                ? `${cell.entries[0].name}${cell.entries.length > 1 ? ` (+${cell.entries.length - 1})` : ''}`
                : 'Prazno';
            return `
                <button type="button" class="map-shelf-cell ${statusCls} ${matchCls} ${dimCls}" data-map-shelf="${esc(cell.code)}">
                    <div class="map-shelf-top">
                        <span>${esc(cell.code)}</span>
                        <span>${cell.totalBoxes > 0 ? `${cell.totalBoxes} šk.` : '—'}</span>
                    </div>
                    <div class="map-shelf-preview">${esc(preview)}</div>
                </button>
            `;
        };

        container.innerHTML = `
            <div class="card">
                <div class="card-head">
                    <div>
                        <h2 class="card-title">Vizualni zemljevid regalov (A/0/0–Z/5/5)</h2>
                        <div class="muted">
                            Zasedeno ${model.occupiedGridShelves} / ${model.totalGridShelves} polic (${occPct}%) · Skupaj ${model.totalMappedBoxes} škatel
                            ${model.attentionShelvesCount > 0 ? ` · Opozorila: ${model.attentionShelvesCount}` : ''}
                            ${hasSearch ? ` · Zadetki: ${model.matchedShelvesCount}` : ''}
                        </div>
                    </div>
                    <div class="row-gap">
                        <button type="button" class="btn btn-sm" id="btnMapLayoutSetup">⚙️ Postavitev regalov & QR</button>
                    </div>
                </div>
                <div class="progress-track"><div class="progress-fill" style="width:${occPct}%"></div></div>
                <div class="row-gap" style="margin-bottom:12px;">
                    <input id="mapSearchInput" type="text" value="${esc(state.mapQuery)}" placeholder="Osvetli artikel, SKU, črtno kodo ali polico na zemljevidu..." style="flex:1;min-width:220px;">
                </div>
                <div class="chips" id="mapFilterChips">
                    <button type="button" class="chip ${state.mapFilter === 'all' ? 'active' : ''}" data-mf="all">Vse police</button>
                    <button type="button" class="chip ${state.mapFilter === 'occupied' ? 'active' : ''}" data-mf="occupied">Zasedene (${model.occupiedGridShelves})</button>
                    <button type="button" class="chip ${state.mapFilter === 'empty' ? 'active' : ''}" data-mf="empty">Prazne (${Math.max(0, model.totalGridShelves - model.occupiedGridShelves)})</button>
                    <button type="button" class="chip ${state.mapFilter === 'attention' ? 'active' : ''}" data-mf="attention">Opozorila (${model.attentionShelvesCount})</button>
                </div>
                <div class="map-row-bar" id="mapRowBar">
                    ${model.rows.map((r) => `
                        <button type="button" class="map-row-chip ${state.mapRowLetter === r.letter ? 'active' : ''} ${hasSearch && r.matchedCount > 0 ? 'matched' : ''}" data-mrow="${esc(r.letter)}">
                            <span>${esc(r.letter)}</span>
                            <small>${r.occupiedShelves}/${r.totalShelves}</small>
                        </button>
                    `).join('')}
                    ${model.otherLocations.length > 0 ? `
                        <button type="button" class="map-row-chip ${state.mapRowLetter === 'OTHER' ? 'active' : ''}" data-mrow="OTHER">
                            <span>Ostale</span>
                            <small>${model.otherLocations.length} lok.</small>
                        </button>
                    ` : ''}
                    ${model.rows.length > 1 ? `
                        <button type="button" class="map-row-chip ${state.mapRowLetter === 'ALL' ? 'active' : ''}" data-mrow="ALL">
                            <span>Vse vrste</span>
                            <small>${model.rows.length}</small>
                        </button>
                    ` : ''}
                </div>
            </div>

            <div id="mapGridHost">
                ${state.mapRowLetter === 'OTHER'
                    ? `
                        <div class="card">
                            <h3 class="card-title" style="margin-bottom:10px;">Ostale lokacije (${model.otherLocations.length})</h3>
                            <div class="map-rack-grid">${model.otherLocations.map(renderCellBtn).join('')}</div>
                        </div>
                    `
                    : (rowsToShow.length === 0
                        ? `<div class="card"><p class="muted">Ni konfiguriranih vrst regalov.</p></div>`
                        : rowsToShow.map((row) => `
                            <div class="card map-row-section">
                                <div class="map-row-section-head">
                                    <h3 class="card-title" style="margin:0;">Vrsta ${esc(row.letter)}</h3>
                                    <span class="muted">${row.occupiedShelves}/${row.totalShelves} polic · ${row.totalBoxes} škatel</span>
                                </div>
                                <div class="map-rack-grid">
                                    ${row.racks.map((col) => `
                                        <div class="map-rack-col">
                                            <div class="map-rack-head">
                                                <span>Regal ${esc(col.rackKey)}</span>
                                                <span class="muted">${col.totalBoxes} šk.</span>
                                            </div>
                                            ${col.shelvesTopDown.map(renderCellBtn).join('')}
                                        </div>
                                    `).join('')}
                                </div>
                            </div>
                        `).join(''))}
            </div>
        `;

        const mapInp = document.getElementById('mapSearchInput');
        mapInp?.addEventListener('input', () => {
            state.mapQuery = mapInp.value;
            const pos = mapInp.selectionStart || 0;
            renderZemljevidTab(container);
            const refreshed = document.getElementById('mapSearchInput');
            if (refreshed) {
                refreshed.focus();
                refreshed.setSelectionRange(pos, pos);
            }
        });

        document.getElementById('btnMapLayoutSetup')?.addEventListener('click', () => {
            state.policeSubTab = 'qrlabels';
            switchTab('police');
        });

        document.getElementById('mapFilterChips')?.addEventListener('click', (e) => {
            const btn = e.target.closest('button[data-mf]');
            if (!btn) return;
            state.mapFilter = btn.dataset.mf;
            renderZemljevidTab(container);
        });

        document.getElementById('mapRowBar')?.addEventListener('click', (e) => {
            const btn = e.target.closest('button[data-mrow]');
            if (!btn) return;
            state.mapRowLetter = btn.dataset.mrow;
            renderZemljevidTab(container);
        });

        document.getElementById('mapGridHost')?.addEventListener('click', (e) => {
            const cell = e.target.closest('button[data-map-shelf]');
            if (!cell) return;
            openShelfDetailModal(cell.dataset.mapShelf);
        });
    }

    // --- PAKET B: GLOBALNO ISKANJE (Ctrl+K / /) IN USB ČITALNIK ---
    function openGlobalSearchModal() {
        const shelfModel = buildWebRackMapModel('');
        const quickCommands = [
            { id: 'cmd_izdaja', title: '📦 Nova izdaja blaga', sub: 'Odpri blagajno in košarico izdaje', run: () => { closeModal(); switchTab('izdaja'); } },
            { id: 'cmd_inventura', title: '📋 Inventura in štetje', sub: 'Odpri voden popis zalog', run: () => { closeModal(); switchTab('inventura'); } },
            { id: 'cmd_zemljevid', title: '🗺️ Zemljevid regalov', sub: 'Vizualni pregled zasedenosti A/0/0–Z/5/5', run: () => { closeModal(); switchTab('zemljevid'); } },
            { id: 'cmd_new_art', title: '+ Dodaj nov artikel', sub: 'Ustvari nov izdelek v bazi', run: () => openArticleEditModal(null) },
            { id: 'cmd_barcodes', title: '🔗 Upravljaj črtne kode', sub: 'Poveži EAN kode s šiframi', run: () => openBarcodeManagerModal() },
            { id: 'cmd_qr', title: '🏷️ QR nalepke regalov (6×6 cm)', sub: 'Konfigurator in PDF tisk', run: () => { state.policeSubTab = 'qrlabels'; closeModal(); switchTab('police'); } },
        ];

        let selectedIdx = 0;
        let currentActions = [];

        openModal({
            title: 'Hitro globalno iskanje',
            subtitle: 'Išči artikle, črtne kode, regale ali hitre ukaze (↑/↓, Enter)',
            bodyHtml: `
                <div class="field">
                    <input id="globalSearchInput" type="text" placeholder="Vpiši SKU, naziv, črtno kodo ali oznako police (npr. A/0/1)..." autofocus>
                </div>
                <div id="globalSearchResults" style="max-height:380px;overflow-y:auto;"></div>
            `,
            onMount: () => {
                const inp = document.getElementById('globalSearchInput');
                const host = document.getElementById('globalSearchResults');

                function renderResults() {
                    if (!host) return;
                    const q = String(inp?.value || '').trim().toLowerCase();
                    currentActions = [];

                    const artHits = (q
                        ? state.items.filter((it) => itemMatchesQuery(it, q))
                        : state.items
                    ).slice(0, 7);

                    const shelfList = Object.values(shelfModel.allCellsByCode)
                        .filter((c) => c.totalBoxes > 0 || (q && c.code.toLowerCase().includes(q)))
                        .filter((c) => !q || c.code.toLowerCase().includes(q) || c.entries.some((e) => e.name.toLowerCase().includes(q) || e.sku.toLowerCase().includes(q)))
                        .slice(0, 5);

                    const cmdHits = quickCommands.filter((cm) =>
                        !q || cm.title.toLowerCase().includes(q) || cm.sub.toLowerCase().includes(q)
                    );

                    const sections = [];
                    if (artHits.length > 0) {
                        sections.push(`<div class="cmd-group-title">Artikli (${artHits.length})</div><div class="cmd-list">` +
                            artHits.map((it) => {
                                const idx = currentActions.length;
                                currentActions.push(() => openArticleDetailModal(it.sku));
                                return `
                                    <button type="button" class="cmd-row ${idx === selectedIdx ? 'selected' : ''}" data-cmd-idx="${idx}">
                                        <div class="cmd-row-main">
                                            <div class="cmd-row-title"><span class="sku-code">${esc(it.sku)}</span> · ${esc(it.name)}</div>
                                            <div class="cmd-row-sub">Regal: ${esc(it.primaryShelf || '—')} · Zaloga: ${it.completeSets}</div>
                                        </div>
                                        <span class="pill ${it.completeSets > 0 ? 'ok' : 'danger'}">${it.completeSets}</span>
                                    </button>
                                `;
                            }).join('') + `</div>`);
                    }
                    if (shelfList.length > 0) {
                        sections.push(`<div class="cmd-group-title">Regali & police (${shelfList.length})</div><div class="cmd-list">` +
                            shelfList.map((c) => {
                                const idx = currentActions.length;
                                currentActions.push(() => openShelfDetailModal(c.code));
                                return `
                                    <button type="button" class="cmd-row ${idx === selectedIdx ? 'selected' : ''}" data-cmd-idx="${idx}">
                                        <div class="cmd-row-main">
                                            <div class="cmd-row-title">Polica ${esc(c.code)}</div>
                                            <div class="cmd-row-sub">${c.entries.length > 0 ? c.entries.slice(0, 2).map((e) => e.name).join(', ') : 'Prazna polica'}</div>
                                        </div>
                                        <span class="pill info">${c.totalBoxes} šk.</span>
                                    </button>
                                `;
                            }).join('') + `</div>`);
                    }
                    if (cmdHits.length > 0) {
                        sections.push(`<div class="cmd-group-title">Hitri ukazi</div><div class="cmd-list">` +
                            cmdHits.map((cm) => {
                                const idx = currentActions.length;
                                currentActions.push(cm.run);
                                return `
                                    <button type="button" class="cmd-row ${idx === selectedIdx ? 'selected' : ''}" data-cmd-idx="${idx}">
                                        <div class="cmd-row-main">
                                            <div class="cmd-row-title">${esc(cm.title)}</div>
                                            <div class="cmd-row-sub">${esc(cm.sub)}</div>
                                        </div>
                                    </button>
                                `;
                            }).join('') + `</div>`);
                    }

                    if (selectedIdx >= currentActions.length) selectedIdx = 0;
                    host.innerHTML = sections.length > 0
                        ? sections.join('')
                        : '<p class="muted">Ni najdenih zadetkov za vneseni pojem.</p>';
                }

                renderResults();
                inp?.focus();
                inp?.addEventListener('input', () => {
                    selectedIdx = 0;
                    renderResults();
                });
                inp?.addEventListener('keydown', (ev) => {
                    if (ev.key === 'ArrowDown') {
                        ev.preventDefault();
                        if (currentActions.length > 0) {
                            selectedIdx = (selectedIdx + 1) % currentActions.length;
                            renderResults();
                        }
                    } else if (ev.key === 'ArrowUp') {
                        ev.preventDefault();
                        if (currentActions.length > 0) {
                            selectedIdx = (selectedIdx - 1 + currentActions.length) % currentActions.length;
                            renderResults();
                        }
                    } else if (ev.key === 'Enter' && currentActions[selectedIdx]) {
                        ev.preventDefault();
                        currentActions[selectedIdx]();
                    }
                });
                host?.addEventListener('click', (ev) => {
                    const row = ev.target.closest('button[data-cmd-idx]');
                    if (!row) return;
                    const idx = Number(row.dataset.cmdIdx);
                    if (currentActions[idx]) currentActions[idx]();
                });
            },
        });
    }

    function handleGlobalUsbScan(rawCode) {
        const code = String(rawCode || '').trim();
        if (!code || !state.user) return;
        const shelfQr = extractShelfQrCode(code);
        if (shelfQr) {
            if (state.activeTab === 'inventura' && activeAuditScanHandler) {
                activeAuditScanHandler(code);
                return;
            }
            const parsed = parseGridShelfCode(shelfQr);
            if (parsed) state.mapRowLetter = parsed.letter;
            showToast(`USB sken regala: ${shelfQr}`);
            switchTab('zemljevid');
            openShelfDetailModal(shelfQr);
            return;
        }
        if (state.activeTab === 'inventura' && activeAuditScanHandler) {
            activeAuditScanHandler(code);
            return;
        }
        const hit = findItemByCodeOrQuery(code);
        if (state.activeTab === 'izdaja') {
            if (hit) addToDispatchCart(hit.item.sku, 'complete_set');
            else openPairUnknownBarcodeModal(code);
            return;
        }
        if (hit) {
            openArticleDetailModal(hit.item.sku);
        } else {
            openPairUnknownBarcodeModal(code);
        }
    }

    // --- SHELL & ROUTING ---
    async function switchTab(tab, opts = {}) {
        const cleanTab = VALID_TABS.includes(tab) ? tab : 'pregled';
        state.activeTab = cleanTab;
        if (opts.updateHash !== false && window.location.hash !== `#${cleanTab}`) {
            window.location.hash = `#${cleanTab}`;
        }
        document.querySelectorAll('.tab-btn[data-tab]').forEach((b) => {
            b.classList.toggle('active', b.dataset.tab === cleanTab);
        });
        renderTabContent();
        try {
            if (cleanTab === 'pregled') { await loadDashboard(); renderTabContent(); }
            if (cleanTab === 'police') { await loadPoliceData(); renderTabContent(); }
            if (cleanTab === 'premiki') { await loadLogs(); renderTabContent(); }
            if (cleanTab === 'uporabniki') {
                await Promise.all([
                    loadAppRelease(),
                    state.user?.role === 'admin' ? loadAdminUsers() : Promise.resolve(),
                ]);
                renderTabContent();
            }
        } catch (err) {
            showToast(err.message, 'err');
        }
    }

    function renderTabContent() {
        const container = document.getElementById('tabContent');
        if (!container) return;
        if (state.activeTab !== 'inventura') {
            activeAuditScanHandler = null;
        }
        if (state.activeTab === 'pregled') renderPregledTab(container);
        else if (state.activeTab === 'izdaja') renderIzdajaTab(container);
        else if (state.activeTab === 'inventura') renderInventuraTab(container);
        else if (state.activeTab === 'zaloga') renderZalogaTab(container);
        else if (state.activeTab === 'zemljevid') renderZemljevidTab(container);
        else if (state.activeTab === 'police') renderPoliceTab(container);
        else if (state.activeTab === 'premiki') renderPremikiTab(container);
        else if (state.activeTab === 'uporabniki') renderUporabnikiTab(container);
        updateTabBadges();
    }

    function renderMainShell() {
        const isAdmin = state.user?.role === 'admin';
        const tabs = [
            ['pregled', 'Pregled'],
            ['izdaja', 'Izdaja'],
            ['inventura', 'Inventura'],
            ['zaloga', 'Zaloga'],
            ['zemljevid', 'Zemljevid'],
            ['police', 'Police & Škatle'],
            ['premiki', 'Premiki'],
            ['uporabniki', isAdmin ? 'Administracija' : 'Profil & Sinhro'],
        ];

        appRoot.innerHTML = `
            <header class="topbar no-print">
                <div class="topbar-inner">
                    <div class="brand-row">
                        <div class="brand-badge">S</div>
                        <div>
                            <div class="brand-title">Skladišče Portal</div>
                            <div class="brand-meta">${esc(state.user.displayName)} (${isAdmin ? 'Skrbnik' : 'Osebje'})</div>
                        </div>
                    </div>
                    <div class="topbar-actions">
                        <span class="pill ok" id="syncMetaPill">Povezan</span>
                        <button type="button" class="btn btn-sm" id="btnTopbarSearch" title="Hitro iskanje (Ctrl+K ali /)">🔍 Išči (Ctrl+K)</button>
                        <button type="button" class="btn btn-primary btn-sm" id="btnTopbarScan">📷 Skeniraj</button>
                        <button type="button" class="btn btn-sm" id="btnThemeToggle">${state.theme === 'dark' ? '☀️ Svetla tema' : '🌙 Temna tema'}</button>
                        <button type="button" class="btn btn-sm" id="btnQuickRefresh">Osveži</button>
                        <button type="button" class="btn btn-danger btn-sm" id="btnLogout">Odjava</button>
                    </div>
                </div>
                <nav class="nav-tabs">
                    ${tabs.map(([id, lbl]) => `
                        <button type="button" class="tab-btn ${state.activeTab === id ? 'active' : ''}" data-tab="${id}">
                            <span>${lbl}</span>
                            <span class="tab-badge" id="tabBadge_${id}" hidden></span>
                        </button>
                    `).join('')}
                </nav>
            </header>
            <main class="main-container" id="tabContent"></main>
        `;

        updateTopBarMeta();

        appRoot.querySelectorAll('.tab-btn[data-tab]').forEach((b) => {
            b.addEventListener('click', () => switchTab(b.dataset.tab));
        });

        document.getElementById('btnTopbarSearch')?.addEventListener('click', openGlobalSearchModal);
        document.getElementById('btnTopbarScan')?.addEventListener('click', () => openUniversalCameraScanner('barcode'));
        document.getElementById('btnThemeToggle')?.addEventListener('click', toggleTheme);
        document.getElementById('btnQuickRefresh')?.addEventListener('click', async () => {
            try {
                await refreshActiveData();
                updateTopBarMeta();
                renderTabContent();
                showToast('Podatki osveženi s strežnika.');
            } catch (err) {
                showToast(err.message, 'err');
            }
        });

        document.getElementById('btnLogout')?.addEventListener('click', async () => {
            try {
                await api('logout', { method: 'POST' });
            } catch {
                // Ignore logout errors
            }
            if (pollTimer) clearInterval(pollTimer);
            state.user = null;
            state.csrfToken = '';
            closeModal();
            render();
        });

        renderTabContent();
    }

    function render() {
        if (state.loading) {
            appRoot.innerHTML = `<div class="loading-shell"><div class="brand-badge">S</div><p>Nalaganje...</p></div>`;
            return;
        }
        if (state.needsSetup) {
            renderSetupView();
            return;
        }
        if (!state.user) {
            renderLoginView();
            return;
        }
        renderMainShell();
    }

    window.addEventListener('hashchange', () => {
        if (!state.user) return;
        const hashTab = getTabFromHash();
        if (hashTab !== state.activeTab) {
            switchTab(hashTab, { updateHash: false });
        }
    });

    // Globalne bližnjice (Ctrl+K / /) in zajem USB čitalnika (wedge)
    let usbBuffer = '';
    let usbLastKeyMs = 0;
    const isEditableElement = (el) => {
        if (!el) return false;
        const tag = String(el.tagName || '').toUpperCase();
        return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || el.isContentEditable;
    };

    document.addEventListener('keydown', (e) => {
        if (!state.user) return;
        const keyLower = String(e.key || '').toLowerCase();

        if ((e.ctrlKey || e.metaKey) && keyLower === 'k') {
            e.preventDefault();
            openGlobalSearchModal();
            return;
        }
        if (e.key === '/' && !state.modalOpen && !isEditableElement(e.target)) {
            e.preventDefault();
            openGlobalSearchModal();
            return;
        }

        if (state.modalOpen || isEditableElement(e.target)) {
            usbBuffer = '';
            return;
        }

        const now = Date.now();
        if (e.key === 'Enter') {
            if (usbBuffer.length >= 4 && (now - usbLastKeyMs) <= 250) {
                e.preventDefault();
                const code = usbBuffer.trim();
                usbBuffer = '';
                handleGlobalUsbScan(code);
            } else {
                usbBuffer = '';
            }
            return;
        }

        if (e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
            if ((now - usbLastKeyMs) > 90) {
                usbBuffer = '';
            }
            usbBuffer += e.key;
            usbLastKeyMs = now;
        }
    });

    bootstrap();
})();
