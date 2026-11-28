import { memo, useMemo } from 'react';

export interface SparkPoint {
  i: number;
  mb: number;
}

interface MiniSpeedSparklineProps {
  data: SparkPoint[];
  darkMode: boolean;
}

const VIEW_W = 120;
const VIEW_H = 32;
const PAD_Y = 3;

function buildSmoothPaths(points: { x: number; y: number }[]): {
  linePath: string;
  areaPath: string;
} {
  if (points.length === 0) {
    return { linePath: '', areaPath: '' };
  }
  if (points.length === 1) {
    const { x, y } = points[0];
    return {
      linePath: `M ${x} ${y} L ${VIEW_W} ${y}`,
      areaPath: `M ${x} ${y} L ${VIEW_W} ${y} L ${VIEW_W} ${VIEW_H} L ${x} ${VIEW_H} Z`,
    };
  }

  let d = `M ${points[0].x.toFixed(1)} ${points[0].y.toFixed(1)}`;
  for (let idx = 0; idx < points.length - 1; idx += 1) {
    const p0 = points[idx];
    const p1 = points[idx + 1];
    const midX = ((p0.x + p1.x) / 2).toFixed(1);
    d += ` C ${midX} ${p0.y.toFixed(1)}, ${midX} ${p1.y.toFixed(1)}, ${p1.x.toFixed(1)} ${p1.y.toFixed(1)}`;
  }

  const last = points[points.length - 1];
  const area = `${d} L ${last.x.toFixed(1)} ${VIEW_H} L ${points[0].x.toFixed(1)} ${VIEW_H} Z`;
  return { linePath: d, areaPath: area };
}

export const MiniSpeedSparkline = memo(function MiniSpeedSparkline({
  data,
  darkMode,
}: MiniSpeedSparklineProps) {
  const strokeColor = darkMode ? '#60A5FA' : '#2563EB';

  const { linePath, areaPath } = useMemo(() => {
    if (data.length === 0) return { linePath: '', areaPath: '' };

    let minVal = data[0].mb;
    let maxVal = data[0].mb;
    for (let idx = 1; idx < data.length; idx += 1) {
      const v = data[idx].mb;
      if (v < minVal) minVal = v;
      if (v > maxVal) maxVal = v;
    }

    const span = maxVal - minVal;
    const usableH = VIEW_H - PAD_Y * 2;
    const denomX = Math.max(1, data.length - 1);

    const coords = data.map((pt, idx) => {
      const x = (idx / denomX) * VIEW_W;
      const y =
        span < 0.01
          ? maxVal <= 0
            ? VIEW_H - 2
            : VIEW_H / 2
          : PAD_Y + (1 - (pt.mb - minVal) / span) * usableH;
      return { x, y };
    });

    return buildSmoothPaths(coords);
  }, [data]);

  return (
    <svg
      viewBox={`0 0 ${VIEW_W} ${VIEW_H}`}
      preserveAspectRatio="none"
      className="h-full w-full overflow-visible"
      aria-hidden="true"
    >
      <defs>
        <linearGradient id="mini-spark-grad" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor={strokeColor} stopOpacity={0.28} />
          <stop offset="100%" stopColor={strokeColor} stopOpacity={0.0} />
        </linearGradient>
      </defs>
      {areaPath && <path d={areaPath} fill="url(#mini-spark-grad)" />}
      {linePath && (
        <path
          d={linePath}
          fill="none"
          stroke={strokeColor}
          strokeWidth={2}
          strokeLinecap="round"
          vectorEffect="non-scaling-stroke"
        />
      )}
    </svg>
  );
});
