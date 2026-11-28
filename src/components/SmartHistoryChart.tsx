import {
  Area,
  AreaChart,
  CartesianGrid,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import type { FlashZonePoint, SmartHistoryPoint } from '../data/mockDrives';
import { haptics } from '../utils/haptics';

export type SmartMetricKey = 'reallocated' | 'pending' | 'temperature' | 'wearPercent';

interface MetricConfig {
  key: SmartMetricKey;
  attrId: string;
  shortLabel: string;
  title: string;
  unit: string;
  color: string;
  stepped: boolean;
  domain: [number, number | 'dataMax'];
  warnThreshold?: number;
}

export const SMART_METRICS: MetricConfig[] = [
  {
    key: 'reallocated',
    attrId: '0x05',
    shortLabel: 'Realloc',
    title: 'Reallocated Sectors',
    unit: 'sectors',
    color: '#D97706',
    stepped: true,
    domain: [0, 4],
    warnThreshold: 1,
  },
  {
    key: 'pending',
    attrId: '0xC5',
    shortLabel: 'Pending',
    title: 'Current Pending Sectors',
    unit: 'sectors',
    color: '#EF4444',
    stepped: true,
    domain: [0, 3],
    warnThreshold: 1,
  },
  {
    key: 'temperature',
    attrId: '0xC2',
    shortLabel: 'Temp',
    title: 'Drive Temperature',
    unit: '°C',
    color: '#2563EB',
    stepped: false,
    domain: [20, 50],
    warnThreshold: 45,
  },
  {
    key: 'wearPercent',
    attrId: '0xE7',
    shortLabel: 'Wear',
    title: 'SSD Wear Level',
    unit: '%',
    color: '#059669',
    stepped: false,
    domain: [0, 10],
  },
];

interface SmartHistoryChartProps {
  history: SmartHistoryPoint[];
  selectedMetric: SmartMetricKey;
  onSelectMetric: (metric: SmartMetricKey) => void;
  darkMode: boolean;
}

export function SmartHistoryChart({
  history,
  selectedMetric,
  onSelectMetric,
  darkMode,
}: SmartHistoryChartProps) {
  const config = SMART_METRICS.find((m) => m.key === selectedMetric) ?? SMART_METRICS[0];
  const latest = history[history.length - 1];
  const first = history[0];
  const latestValue = latest ? latest[config.key] : 0;
  const delta = latest && first ? latest[config.key] - first[config.key] : 0;

  const strokeColor =
    config.key === 'temperature' && darkMode
      ? '#60A5FA'
      : config.key === 'wearPercent' && darkMode
        ? '#34D399'
        : config.key === 'reallocated' && darkMode
          ? '#FBBF24'
          : config.color;

  const gridStroke = darkMode ? '#242D3F' : '#E2E8F0';
  const tickColor = darkMode ? '#94A3B8' : '#64748B';
  const cardCls = darkMode
    ? 'border-[#242D3F] bg-[#131822] text-[#F8FAFC]'
    : 'border-[#DDE3EE] bg-white text-[#0F172A] shadow-[0_2px_10px_-4px_rgba(15,23,42,0.06)]';
  const mutedCls = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';
  const segmentBg = darkMode ? 'bg-[#0B0E14] border-[#242D3F]' : 'bg-[#F1F5F9] border-[#DDE3EE]';
  const gradientId = `smart-grad-${config.key}`;

  return (
    <div className={`rounded-2xl border p-4 ${cardCls}`}>
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="truncate text-[14px] font-semibold">
            {config.title} · {config.attrId}
          </h3>
          <p className={`mt-0.5 font-mono text-[11px] tabular-nums ${mutedCls}`}>
            {history.length} snapshots · {latest?.poh.toLocaleString() ?? 0} POH
          </p>
        </div>
        <div className="shrink-0 text-right font-mono tabular-nums">
          <span className="block text-[18px] font-bold leading-none" style={{ color: strokeColor }}>
            {latestValue}
            {config.unit === '%' ? '%' : config.unit === '°C' ? '°C' : ''}
          </span>
          <span className={`mt-1 block text-[10px] ${mutedCls}`}>
            {delta > 0 ? `+${delta}` : delta} over 6m
          </span>
        </div>
      </div>

      {/* Interactive metric selector */}
      <div
        className={`mt-3.5 grid grid-cols-4 gap-1 rounded-xl border p-1 ${segmentBg}`}
        role="tablist"
        aria-label="S.M.A.R.T. history attribute"
      >
        {SMART_METRICS.map((m) => {
          const active = m.key === selectedMetric;
          return (
            <button
              key={m.key}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => {
                haptics.tap();
                onSelectMetric(m.key);
              }}
              className={`min-h-[34px] rounded-lg px-1 text-[11px] font-medium whitespace-nowrap transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                active
                  ? darkMode
                    ? 'bg-[#1D2638] text-[#F8FAFC] font-semibold'
                    : 'bg-white text-[#0F172A] font-semibold shadow-xs'
                  : `${mutedCls} hover:opacity-90`
              }`}
            >
              {m.shortLabel}
            </button>
          );
        })}
      </div>

      {/* Recharts AreaChart */}
      <div className="mt-3.5 h-[176px] w-full">
        <ResponsiveContainer width="100%" height="100%">
          <AreaChart data={history} margin={{ top: 10, right: 10, left: -18, bottom: 4 }}>
            <defs>
              <linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
                <stop offset="5%" stopColor={strokeColor} stopOpacity={0.28} />
                <stop offset="95%" stopColor={strokeColor} stopOpacity={0.02} />
              </linearGradient>
            </defs>
            <CartesianGrid strokeDasharray="3 3" stroke={gridStroke} vertical={false} />
            <XAxis
              dataKey="label"
              tickMargin={8}
              tick={{ fill: tickColor, fontSize: 10, fontFamily: 'JetBrains Mono, monospace' }}
              axisLine={false}
              tickLine={false}
            />
            <YAxis
              domain={config.domain}
              allowDecimals={false}
              tickMargin={6}
              tick={{ fill: tickColor, fontSize: 10, fontFamily: 'JetBrains Mono, monospace' }}
              axisLine={false}
              tickLine={false}
            />
            {config.warnThreshold !== undefined && (
              <ReferenceLine
                y={config.warnThreshold}
                stroke="#EF4444"
                strokeDasharray="4 4"
                strokeOpacity={0.65}
              />
            )}
            <Tooltip
              cursor={{ stroke: tickColor, strokeWidth: 1, strokeDasharray: '3 3' }}
              content={({ active, payload }) => {
                if (!active || !payload?.length) return null;
                const point = payload[0].payload as SmartHistoryPoint;
                const val = point[config.key];
                return (
                  <div
                    className={`rounded-xl border px-2.5 py-2 font-mono text-[11px] tabular-nums shadow-lg ${
                      darkMode
                        ? 'border-[#242D3F] bg-[#0B0E14] text-[#F8FAFC]'
                        : 'border-[#DDE3EE] bg-white text-[#0F172A]'
                    }`}
                  >
                    <p className="font-semibold">
                      {point.label} · {point.poh.toLocaleString()} h
                    </p>
                    <p className="mt-0.5 font-bold" style={{ color: strokeColor }}>
                      {val} {config.unit}
                    </p>
                  </div>
                );
              }}
            />
            <Area
              type={config.stepped ? 'stepAfter' : 'monotone'}
              dataKey={config.key}
              stroke={strokeColor}
              strokeWidth={2}
              fill={`url(#${gradientId})`}
              dot={{ r: 3, fill: strokeColor, strokeWidth: 0 }}
              activeDot={{
                r: 5,
                fill: strokeColor,
                stroke: darkMode ? '#0B0E14' : '#FFFFFF',
                strokeWidth: 2,
              }}
              isAnimationActive={false}
            />
          </AreaChart>
        </ResponsiveContainer>
      </div>
    </div>
  );
}

interface FlashReadSpeedChartProps {
  profile: FlashZonePoint[];
  darkMode: boolean;
}

export function FlashReadSpeedChart({ profile, darkMode }: FlashReadSpeedChartProps) {
  const gridStroke = darkMode ? '#242D3F' : '#E2E8F0';
  const tickColor = darkMode ? '#94A3B8' : '#64748B';
  const lineColor = darkMode ? '#60A5FA' : '#2563EB';
  const mutedCls = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';

  return (
    <div
      className={`rounded-xl border p-3 ${
        darkMode ? 'border-[#242D3F] bg-[#0E131D]' : 'border-[#E2E8F0] bg-[#F8FAFC]'
      }`}
    >
      <div className="mb-2 flex items-baseline justify-between gap-2">
        <span className="truncate text-[12px] font-semibold">LBA Zone Read Speed</span>
        <span className={`shrink-0 font-mono text-[10px] tabular-nums ${mutedCls}`}>
          MB/s · red = errors
        </span>
      </div>
      <div className="h-[148px] w-full">
        <ResponsiveContainer width="100%" height="100%">
          <AreaChart data={profile} margin={{ top: 8, right: 10, left: -16, bottom: 2 }}>
            <defs>
              <linearGradient id="flash-speed-grad" x1="0" y1="0" x2="0" y2="1">
                <stop offset="5%" stopColor={lineColor} stopOpacity={0.28} />
                <stop offset="95%" stopColor={lineColor} stopOpacity={0.02} />
              </linearGradient>
            </defs>
            <CartesianGrid strokeDasharray="3 3" stroke={gridStroke} vertical={false} />
            <XAxis
              dataKey="zone"
              tickMargin={6}
              tick={{ fill: tickColor, fontSize: 10, fontFamily: 'JetBrains Mono, monospace' }}
              axisLine={false}
              tickLine={false}
            />
            <YAxis
              domain={[80, 210]}
              tickMargin={6}
              tick={{ fill: tickColor, fontSize: 10, fontFamily: 'JetBrains Mono, monospace' }}
              axisLine={false}
              tickLine={false}
            />
            <Tooltip
              cursor={{ stroke: tickColor, strokeWidth: 1, strokeDasharray: '3 3' }}
              content={({ active, payload }) => {
                if (!active || !payload?.length) return null;
                const pt = payload[0].payload as FlashZonePoint;
                return (
                  <div
                    className={`rounded-xl border px-2.5 py-1.5 font-mono text-[11px] tabular-nums shadow-lg ${
                      darkMode
                        ? 'border-[#242D3F] bg-[#0B0E14] text-[#F8FAFC]'
                        : 'border-[#DDE3EE] bg-white text-[#0F172A]'
                    }`}
                  >
                    <p className="font-semibold">Zone {pt.zone}</p>
                    <p style={{ color: lineColor }}>{pt.readMbSec} MB/s</p>
                    {pt.errors > 0 && (
                      <p className="text-[#EF4444]">{pt.errors} read error(s)</p>
                    )}
                  </div>
                );
              }}
            />
            <Area
              type="monotone"
              dataKey="readMbSec"
              stroke={lineColor}
              strokeWidth={2}
              fill="url(#flash-speed-grad)"
              dot={(props) => {
                const { cx, cy, payload } = props;
                const hasErr = (payload as FlashZonePoint).errors > 0;
                return (
                  <circle
                    key={`dot-${payload.zone}`}
                    cx={cx}
                    cy={cy}
                    r={hasErr ? 4 : 2.5}
                    fill={hasErr ? '#EF4444' : lineColor}
                  />
                );
              }}
              isAnimationActive={false}
            />
          </AreaChart>
        </ResponsiveContainer>
      </div>
    </div>
  );
}
