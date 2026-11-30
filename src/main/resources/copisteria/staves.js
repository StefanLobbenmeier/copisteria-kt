// Staff lines from the ink, without a model: every row scored by how much
// of it is covered by long horizontal ink runs; rows that score are lines,
// five lines at one spacing are a staff. Port of copisteria's
// vision/page/staves.py.
//
// Part of the JavaScript port of copisteria (Apache-2.0, Copyright 2026
// KobiMusic, https://github.com/kobimusic/copisteria) — see NOTICE.

import { median, percentile } from "./py.js";

function findLines(coverage, x0, x1, minCover) {
	const lines = [];
	const n = coverage.length;
	let y = 0;
	while (y < n) {
		if (coverage[y] < minCover) {
			y++;
			continue;
		}
		const s = y;
		while (y < n && coverage[y] >= minCover) {
			y++;
		}
		let wsum = 0;
		let ysum = 0;
		let lx0 = Number.POSITIVE_INFINITY;
		let lx1 = Number.NEGATIVE_INFINITY;
		let score = 0;
		for (let r = s; r < y; r++) {
			wsum += coverage[r];
			ysum += r * coverage[r];
			lx0 = Math.min(lx0, x0[r]);
			lx1 = Math.max(lx1, x1[r]);
			score = Math.max(score, coverage[r]);
		}
		lines.push({ y: ysum / wsum, x0: lx0, x1: lx1, thickness: y - s, score });
	}
	return lines;
}

function joinSplitLines(lines, frac = 0.3) {
	if (lines.length < 2) {
		return lines;
	}
	const diffs = [];
	for (let i = 1; i < lines.length; i++) {
		diffs.push(lines[i].y - lines[i - 1].y);
	}
	const typical = median(diffs);
	const out = [lines[0]];
	for (const line of lines.slice(1)) {
		const prev = out[out.length - 1];
		if (line.y - prev.y >= frac * typical) {
			out.push(line);
			continue;
		}
		const w0 = prev.score * prev.thickness;
		const w1 = line.score * line.thickness;
		out[out.length - 1] = {
			y: (prev.y * w0 + line.y * w1) / (w0 + w1),
			x0: Math.min(prev.x0, line.x0),
			x1: Math.max(prev.x1, line.x1),
			thickness: prev.thickness + line.thickness,
			score: Math.max(prev.score, line.score),
		};
	}
	return out;
}

function* trials(ys) {
	const diffs = [];
	for (let i = 1; i < ys.length; i++) {
		diffs.push(ys[i] - ys[i - 1]);
	}
	const typical = median(diffs);
	for (let i = 0; i < ys.length; i++) {
		for (let j = i + 1; j < Math.min(i + 9, ys.length); j++) {
			for (let k = 1; k < 5; k++) {
				const sp = (ys[j] - ys[i]) / k;
				if (sp >= 0.6 * typical && sp <= 1.5 * typical) {
					yield [i, sp];
				}
			}
		}
	}
}

function staffAt(ys, top, sp, tol) {
	const members = [top];
	for (let k = 1; k < 5; k++) {
		const target = ys[top] + k * sp;
		let m = -1;
		let best = Number.POSITIVE_INFINITY;
		for (let i = top + 1; i < ys.length; i++) {
			const off = Math.abs(ys[i] - target);
			if (off < best) {
				best = off;
				m = i;
			}
		}
		if (m < 0 || best > tol * sp) {
			return null;
		}
		members.push(m);
	}
	return new Set(members).size === 5 ? members : null;
}

export function makeStaff(lines) {
	const top = lines[0].y;
	const bottom = lines[lines.length - 1].y;
	return {
		lines,
		top,
		bottom,
		spacing: (bottom - top) / (lines.length - 1),
		x0: Math.min(...lines.map((l) => l.x0)),
		x1: Math.max(...lines.map((l) => l.x1)),
	};
}

function groupStaves(lines, tol = 0.25) {
	const ys = lines.map((l) => l.y);
	if (ys.length < 5) {
		return [];
	}
	const found = [];
	const seen = new Set();
	for (const [top, sp] of trials(ys)) {
		const members = staffAt(ys, top, sp, tol);
		if (!members) {
			continue;
		}
		const key = members.join(",");
		if (seen.has(key)) {
			continue;
		}
		seen.add(key);
		const run = members.map((m) => lines[m]);
		if (
			Math.min(...run.map((l) => l.x1)) <= Math.max(...run.map((l) => l.x0))
		) {
			continue;
		}
		found.push({ score: run.reduce((s, l) => s + l.score, 0), members });
	}
	found.sort((a, b) => b.score - a.score);
	const used = new Set();
	const staves = [];
	for (const { members } of found) {
		if (members.every((m) => !used.has(m))) {
			for (const m of members) {
				used.add(m);
			}
			staves.push(makeStaff(members.map((m) => lines[m])));
		}
	}
	return staves.sort((a, b) => a.top - b.top);
}

/**
 * Staff lines of an 8-bit grey page. Returns { staves, lines, spacing }
 * (spacing: the median staff's, 0 without staves).
 */
export function findStaves(
	gray,
	width,
	height,
	{
		minRunFrac = 0.05,
		relCover = 0.7,
		floorCover = 0.05,
		closePx = 2,
		paperTol = 0,
	} = {},
) {
	const minRun = Math.max(8, Math.trunc(minRunFrac * width));
	const bytes = gray.byteOffset === 0 && gray.byteLength === gray.buffer.byteLength
		? gray.buffer
		: gray.buffer.slice(gray.byteOffset, gray.byteOffset + gray.byteLength);
	const profile = new Float64Array(globalThis.staffProfile(bytes, width, height, closePx, minRun, paperTol)).slice();
	const coverage = profile.subarray(0, height);
	const x0 = profile.subarray(height, 2 * height);
	const x1 = profile.subarray(2 * height);
	const minCover = Math.max(floorCover, relCover * percentile(coverage, 95));
	const lines = joinSplitLines(findLines(coverage, x0, x1, minCover));
	const staves = groupStaves(lines);
	const sps = staves.map((s) => s.spacing).sort((a, b) => a - b);
	return { staves, lines, spacing: sps.length ? sps[sps.length >> 1] : 0 };
}
