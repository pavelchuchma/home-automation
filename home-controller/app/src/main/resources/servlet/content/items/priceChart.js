'use strict';

/*
 * Electricity price chart of the settings dialogs: price steps over a time axis, lanes under the plot that share
 * the axis, and a tip with the slot under the pointer. A dialog adds its own marks through the under and over hooks.
 */

const PRICE_CHART_SLOT_MS = 15 * 60_000;
const PRICE_CHART_COLOR = '#3b5f8f';
// layout of the chart in SVG units
const PRICE_CHART = {W: 360, L: 34, R: 26, T: 12, plotB: 128, laneH: 8, laneGap: 3};

/**
 * Whether the page has the electricity price widget, the source of the prices.
 */
function priceChartAvailable() {
    return typeof EPriceItem !== 'undefined' && !!EPriceItem.instance;
}

/**
 * Prices of the electricity price widget on the page; null until it has data.
 */
function priceChartPrices() {
    const p = priceChartAvailable() ? EPriceItem.instance : null;
    return p && p.updatedWithValidData ? p.data : null;
}

function priceChartPriceAt(prices, t) {
    const v = prices && prices.values.find(p => p.time <= t && t < p.time + PRICE_CHART_SLOT_MS);
    return v ? v.price : null;
}

function priceChartClock(millis) {
    const d = new Date(millis);
    return `${d.getHours()}:${String(d.getMinutes()).padStart(2, '0')}`;
}

/**
 * Daily ranges "H:mm-H:mm;..." as absolute [from, to] pairs between x0 and x1; none while they are invalid.
 */
function priceChartRangesAbsolute(rangesStr, x0, x1) {
    if (!rangesStr || SettingsSheet.validateRanges(rangesStr)) return [];
    const out = [];
    const day = new Date(x0);
    day.setHours(0, 0, 0, 0);
    for (let d = day.getTime(); d < x1; d += 24 * 3_600_000) {
        SettingsSheet.parseRanges(rangesStr).flatMap(SettingsSheet.segments).forEach(([s, e]) => {
            const a = Math.max(x0, new Date(d).setHours(0, s, 0, 0)), b = Math.min(x1, new Date(d).setHours(0, e, 0, 0));
            if (b > a) out.push([a, b]);
        });
    }
    return out;
}

/**
 * The chart from x0 to x1. opts: {now, x0, x1, label, tickHours, lanes: [{label, color, opacity, blocks}], under, over};
 * blocks are absolute [from, to] pairs. under(c) and over(c) return SVG drawn under the price line and over
 * everything; c: {prices, x(time), y(price), x0, x1, yMax, lanesBottom}.
 */
function priceChartSvg(opts) {
    const {W, L, R, T, plotB, laneH, laneGap} = PRICE_CHART;
    const {now, x0, x1, lanes} = opts;
    const prices = priceChartPrices();
    const laneTop = plotB + 6;
    const lanesBottom = laneTop + lanes.length * (laneH + laneGap) - laneGap;
    const H = lanesBottom + 26;
    if (!prices) {
        return `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Electricity price"><text x="${W / 2}" y="${H / 2}"
            font-size="11" fill="#5b665f" text-anchor="middle">Waiting for the prices…</text></svg>`;
    }
    const x = t => L + (W - L - R) * (t - x0) / (x1 - x0);
    const vals = [];
    for (let t = x0; t < x1; t += PRICE_CHART_SLOT_MS) {
        const p = priceChartPriceAt(prices, t);
        if (p !== null) vals.push(p);
    }
    const yMax = Math.ceil((vals.length ? Math.max(...vals) : 6) + 0.4);
    const y = p => T + (plotB - T) * (1 - p / yMax);
    const c = {prices, x, y, x0, x1, yMax, lanesBottom};
    let s = '';
    for (let p = 0; p <= yMax; p++) {
        s += `<line x1="${L}" x2="${W - R}" y1="${y(p)}" y2="${y(p)}" stroke="#c9cfca" stroke-width="${p === 0 ? 1 : .5}"></line>`;
        if (p % 2 === 0) s += `<text x="${L - 5}" y="${y(p) + 3}" font-size="9" fill="#5b665f" text-anchor="end">${p}</text>`;
    }
    s += `<text x="1" y="${T - 4}" font-size="8" fill="#5b665f">Kč/kWh</text>`;
    let unknown = null;
    for (let t = x0; t < x1; t += PRICE_CHART_SLOT_MS) {
        if (priceChartPriceAt(prices, t) === null) {
            unknown = t;
            break;
        }
    }
    if (unknown !== null) {
        s += `<rect x="${x(unknown)}" y="${T}" width="${x(x1) - x(unknown)}" height="${plotB - T}" fill="#eef0ee"></rect>
            <text x="${(x(unknown) + x(x1)) / 2}" y="${(T + plotB) / 2}" font-size="9" fill="#5b665f" text-anchor="middle">prices not published yet</text>`;
    }
    if (opts.under) s += opts.under(c);
    let d = '';
    for (let t = x0; t < x1; t += PRICE_CHART_SLOT_MS) {
        const p = priceChartPriceAt(prices, t);
        if (p === null) break;
        d += `${d ? 'L' : 'M'}${x(t)} ${y(p)} L${x(t + PRICE_CHART_SLOT_MS)} ${y(p)} `;
    }
    s += `<path d="${d}" fill="none" stroke="${PRICE_CHART_COLOR}" stroke-width="1.8" stroke-linejoin="round"></path>`;
    lanes.forEach((lane, i) => {
        const ly = laneTop + i * (laneH + laneGap);
        s += `<rect x="${L}" y="${ly}" width="${W - L - R}" height="${laneH}" rx="2" fill="#eef0ee"></rect>
            <text x="${L - 4}" y="${ly + laneH - 1}" font-size="7.5" fill="#5b665f" text-anchor="end">${lane.label}</text>`;
        lane.blocks.forEach(([a, b]) => {
            s += `<rect x="${x(a)}" y="${ly}" width="${Math.max(1, x(b) - x(a))}" height="${laneH}" rx="2"
                fill="${lane.color}" opacity="${lane.opacity ?? 1}"></rect>`;
        });
    });
    // ticks from the local midnight of the first day
    const firstDay = new Date(x0).setHours(0, 0, 0, 0);
    for (let t = firstDay; t <= x1; t += (opts.tickHours || 4) * 3_600_000) {
        if (t < x0) continue;
        const midnight = new Date(t).getHours() === 0;
        s += `<line x1="${x(t)}" x2="${x(t)}" y1="${lanesBottom}" y2="${lanesBottom + (midnight ? 6 : 3)}" stroke="#5b665f"></line>
            <text x="${x(t)}" y="${H - 12}" font-size="9" fill="#5b665f" text-anchor="middle">${priceChartClock(t)}</text>`;
        if (midnight) s += `<text x="${x(t)}" y="${H - 2}" font-size="8" fill="#5b665f" text-anchor="middle">${SettingsSheet.fmtDay(t)}</text>`;
    }
    s += `<line x1="${x(now)}" x2="${x(now)}" y1="${T}" y2="${lanesBottom + 2}" stroke="#1d2420" stroke-width="1.5"></line>
        <text x="${x(now) + 3}" y="${T + 8}" font-size="8" fill="#1d2420">now</text>`;
    if (opts.over) s += opts.over(c);
    return `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="${opts.label}"
        data-x0="${x0}" data-x1="${x1}" data-h="${H}" data-ymax="${yMax}">${s}</svg>`;
}

/**
 * Shows the time and the price of the slot under the pointer; tipParts(slotStart) returns more texts for it.
 */
function bindPriceChartTip(el, tipParts) {
    const svg = el.querySelector('.settings-chart svg');
    const tip = el.querySelector('.settings-chart-tip');
    if (!svg || !svg.dataset.x0) return;
    const {W, L, R, T, plotB} = PRICE_CHART;
    const x0 = Number(svg.dataset.x0), x1 = Number(svg.dataset.x1), H = Number(svg.dataset.h), yMax = Number(svg.dataset.ymax);
    const fmtKc = v => v.toFixed(2).replace('.', ',');
    const show = ev => {
        const rect = svg.getBoundingClientRect();
        const t = Math.floor((x0 + ((ev.clientX - rect.left) / rect.width * W - L) * (x1 - x0) / (W - L - R)) / PRICE_CHART_SLOT_MS)
            * PRICE_CHART_SLOT_MS;
        const p = priceChartPriceAt(priceChartPrices(), t);
        if (p === null || t < x0 || t >= x1) {
            tip.hidden = true;
            return;
        }
        const parts = [`${priceChartClock(t)}–${priceChartClock(t + PRICE_CHART_SLOT_MS)}`, `${fmtKc(p)} Kč/kWh`, ...tipParts(t)];
        tip.textContent = parts.join(' · ');
        tip.hidden = false;
        const xMid = (L + (W - L - R) * (t + PRICE_CHART_SLOT_MS / 2 - x0) / (x1 - x0)) / W * rect.width;
        tip.style.left = Math.max(90, Math.min(rect.width - 90, xMid)) + 'px';
        tip.style.top = ((T + (plotB - T) * (1 - Math.max(0, p) / yMax)) / H * rect.height) + 'px';
    };
    svg.addEventListener('pointermove', show);
    svg.addEventListener('pointerdown', show);
    svg.addEventListener('pointerleave', () => {
        tip.hidden = true;
    });
}
