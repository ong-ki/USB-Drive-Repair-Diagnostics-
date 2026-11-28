import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  ArrowLeft,
  BatteryFull,
  CheckCircle2,
  ChevronDown,
  HardDrive,
  Home,
  Info,
  Moon,
  RefreshCw,
  Search,
  Sun,
  Terminal,
  Trash2,
  Usb,
  Vibrate,
  Wifi,
  X,
} from 'lucide-react';
import { MiniSpeedSparkline, type SparkPoint } from './components/MiniSpeedSparkline';
import { SectorGrid } from './components/SectorGrid';
import { MOCK_DRIVES, type MockUsbDrive, type SectorState } from './data/mockDrives';
import { haptics, setHapticsEnabled } from './utils/haptics';

const UsbInfoView = lazy(() =>
  import('./components/SubViews').then((m) => ({ default: m.UsbInfoView })),
);
const ScsiConsoleView = lazy(() =>
  import('./components/SubViews').then((m) => ({ default: m.ScsiConsoleView })),
);
const HealthCheckView = lazy(() =>
  import('./components/SubViews').then((m) => ({ default: m.HealthCheckView })),
);

type ActiveRoute = 'dashboard' | 'info' | 'scsi' | 'health';
type RunningMode = 'idle' | 'scan' | 'repair' | 'format';

const TOTAL_CELLS = 100;
const RING_RADIUS = 20;
const RING_CIRCUMFERENCE = 2 * Math.PI * RING_RADIUS;

const FORMAT_STAGES = [
  'Writing Clean MBR (LBA 0)',
  'Writing FAT32 BPB & FSInfo',
  'Initializing FAT1 & FAT2 Tables',
  'Writing Root Directory Cluster',
  'Flushing BOT Bulk Buffers',
] as const;

const BOTTOM_TABS: { id: ActiveRoute; label: string; icon: typeof Home }[] = [
  { id: 'dashboard', label: 'Home', icon: Home },
  { id: 'info', label: 'Info', icon: Info },
  { id: 'scsi', label: 'SCSI', icon: Terminal },
  { id: 'health', label: 'Health', icon: Activity },
];

const TOOL_SHORTCUTS = [
  { id: 'info' as const, label: 'USB Info', icon: Info },
  { id: 'scsi' as const, label: 'SCSI CDB', icon: Terminal },
  { id: 'health' as const, label: 'Health', icon: CheckCircle2 },
];

function buildCompletedScanSectors(drive: MockUsbDrive): SectorState[] {
  return Array.from({ length: TOTAL_CELLS }, (_, idx) => {
    if (drive.simulatedBadIndices.includes(idx)) return 'bad';
    if (drive.simulatedSlowIndices.includes(idx)) return 'slow';
    return 'ok';
  });
}

function buildEmptySectors(): SectorState[] {
  return Array.from({ length: TOTAL_CELLS }, () => 'unscanned');
}

function buildInitialSparkline(nominal: number): SparkPoint[] {
  return [
    { i: 0, mb: Number((nominal * 0.94).toFixed(1)) },
    { i: 1, mb: Number((nominal * 0.98).toFixed(1)) },
    { i: 2, mb: Number((nominal * 0.86).toFixed(1)) },
    { i: 3, mb: Number((nominal * 1.01).toFixed(1)) },
    { i: 4, mb: Number((nominal * 0.95).toFixed(1)) },
    { i: 5, mb: Number((nominal * 0.99).toFixed(1)) },
  ];
}

function SubViewSkeleton({ darkMode }: { darkMode: boolean }) {
  const cardCls = darkMode
    ? 'border-[#242D3F] bg-[#131822]'
    : 'border-[#DDE3EE] bg-white';
  const pulseCls = darkMode ? 'bg-[#1E2638]' : 'bg-[#E2E8F0]';
  return (
    <div className="space-y-3.5" aria-busy="true" aria-label="Loading diagnostics view">
      <div className={`rounded-2xl border p-4 ${cardCls}`}>
        <div className={`h-4 w-36 animate-pulse rounded ${pulseCls}`} />
        <div className={`mt-3 h-28 animate-pulse rounded-xl ${pulseCls}`} />
      </div>
      <div className={`rounded-2xl border p-4 ${cardCls}`}>
        <div className={`h-4 w-44 animate-pulse rounded ${pulseCls}`} />
        <div className={`mt-3 h-20 animate-pulse rounded-xl ${pulseCls}`} />
      </div>
    </div>
  );
}

export default function App() {
  const [darkMode, setDarkMode] = useState(false);
  const [hapticsOn, setHapticsOn] = useState(true);
  const [selectedDriveId, setSelectedDriveId] = useState<string | null>(MOCK_DRIVES[0].id);
  const [activeRoute, setActiveRoute] = useState<ActiveRoute>('dashboard');
  const [deviceSheetOpen, setDeviceSheetOpen] = useState(false);

  const activeDrive = useMemo(
    () => MOCK_DRIVES.find((d) => d.id === selectedDriveId) ?? null,
    [selectedDriveId],
  );

  const [runningMode, setRunningMode] = useState<RunningMode>('idle');
  const [taskTitle, setTaskTitle] = useState<string>('Surface Scan Complete');
  const [progress, setProgress] = useState<number>(1);
  const [currentLba, setCurrentLba] = useState<number>(MOCK_DRIVES[0].totalBlocks);
  const [speedMbSec, setSpeedMbSec] = useState<number>(MOCK_DRIVES[0].nominalReadMbSec);
  const [sparkData, setSparkData] = useState<SparkPoint[]>(() =>
    buildInitialSparkline(MOCK_DRIVES[0].nominalReadMbSec),
  );
  const [sectors, setSectors] = useState<SectorState[]>(() =>
    buildCompletedScanSectors(MOCK_DRIVES[0]),
  );
  const [statusNotice, setStatusNotice] = useState<string | null>(null);
  const [badSectorFlash, setBadSectorFlash] = useState(false);

  const rafIdRef = useRef<number | null>(null);
  const flashTimerRef = useRef<number | null>(null);
  const mainRef = useRef<HTMLElement | null>(null);
  const activeRouteRef = useRef<ActiveRoute>(activeRoute);
  const deviceSheetRef = useRef<boolean>(deviceSheetOpen);
  const historyArmedRef = useRef<boolean>(false);

  const sectorsBufferRef = useRef<SectorState[]>(buildCompletedScanSectors(MOCK_DRIVES[0]));
  const sparkBufferRef = useRef<SparkPoint[]>(
    buildInitialSparkline(MOCK_DRIVES[0].nominalReadMbSec),
  );
  const sparkSeqRef = useRef<number>(6);

  activeRouteRef.current = activeRoute;
  deviceSheetRef.current = deviceSheetOpen;

  // Single-pass sector telemetry calculation
  const { errorCount, scannedCount, healthPercent } = useMemo(() => {
    let errors = 0;
    let scanned = 0;
    let healthy = 0;
    for (let i = 0; i < sectors.length; i += 1) {
      const s = sectors[i];
      if (s !== 'unscanned') {
        scanned += 1;
        if (s === 'bad') errors += 1;
        else if (s === 'ok') healthy += 1;
      }
    }
    const pct = scanned > 0 ? Math.round((healthy / scanned) * 100) : activeDrive ? 100 : 0;
    return { errorCount: errors, scannedCount: scanned, healthPercent: pct };
  }, [sectors, activeDrive]);

  const scrollToTop = useCallback((smooth = true) => {
    const behavior: ScrollBehavior = smooth ? 'smooth' : 'auto';
    mainRef.current?.scrollTo({ top: 0, behavior });
    window.scrollTo({ top: 0, behavior });
  }, []);

  const armBackGuard = useCallback(() => {
    if (!historyArmedRef.current) {
      window.history.pushState({ usbDiagGuard: true }, '');
      historyArmedRef.current = true;
    }
  }, []);

  const navigateToRoute = useCallback(
    (route: ActiveRoute) => {
      if (route !== 'dashboard') {
        armBackGuard();
      }
      setActiveRoute(route);
      requestAnimationFrame(() => scrollToTop(route === 'dashboard'));
    },
    [armBackGuard, scrollToTop],
  );

  const openDeviceSheet = useCallback(() => {
    armBackGuard();
    setDeviceSheetOpen(true);
  }, [armBackGuard]);

  const goHomeAndTop = useCallback(() => {
    setDeviceSheetOpen(false);
    setActiveRoute('dashboard');
    requestAnimationFrame(() => scrollToTop(true));
  }, [scrollToTop]);

  const stopTaskLoop = useCallback(() => {
    if (rafIdRef.current !== null) {
      window.cancelAnimationFrame(rafIdRef.current);
      rafIdRef.current = null;
    }
  }, []);

  useEffect(() => {
    document.documentElement.classList.toggle('dark', darkMode);
  }, [darkMode]);

  useEffect(() => {
    const handlePopState = () => {
      historyArmedRef.current = false;
      const inSubRoute = activeRouteRef.current !== 'dashboard';
      const inSheet = deviceSheetRef.current;
      const isScrolled = (mainRef.current?.scrollTop ?? 0) > 8 || window.scrollY > 8;

      if (inSheet || inSubRoute || isScrolled) {
        haptics.tap();
        setDeviceSheetOpen(false);
        setActiveRoute('dashboard');
        requestAnimationFrame(() => scrollToTop(true));
      }
    };

    window.addEventListener('popstate', handlePopState);
    return () => {
      window.removeEventListener('popstate', handlePopState);
      stopTaskLoop();
      if (flashTimerRef.current !== null) {
        window.clearTimeout(flashTimerRef.current);
      }
    };
  }, [scrollToTop, stopTaskLoop]);

  const prefetchSubViews = useCallback(() => {
    void import('./components/SubViews');
  }, []);

  const triggerBadSectorPulse = useCallback(() => {
    haptics.badSector();
    setBadSectorFlash(true);
    if (flashTimerRef.current !== null) {
      window.clearTimeout(flashTimerRef.current);
    }
    flashTimerRef.current = window.setTimeout(() => {
      setBadSectorFlash(false);
    }, 240);
  }, []);

  const toggleHaptics = useCallback(() => {
    setHapticsOn((prev) => {
      const next = !prev;
      setHapticsEnabled(next);
      if (next) {
        haptics.tap();
      }
      return next;
    });
  }, []);

  const syncBuffersToState = useCallback(() => {
    setSectors([...sectorsBufferRef.current]);
    setSparkData([...sparkBufferRef.current]);
  }, []);

  const startRafLoop = useCallback(
    (
      stepIntervalMs: number,
      uiFlushIntervalMs: number,
      onStep: () => {
        done: boolean;
        forceFlush?: boolean;
        progress: number;
        lba: number;
        speed: number;
        title?: string;
        onComplete?: () => void;
      },
    ) => {
      stopTaskLoop();
      let lastStepTs = performance.now();
      let lastFlushTs = lastStepTs;
      let latestMeta: {
        progress: number;
        lba: number;
        speed: number;
        title?: string;
      } | null = null;
      let pendingForceFlush = false;

      const frame = (now: number) => {
        let completed = false;
        let onCompleteCb: (() => void) | undefined;

        while (now - lastStepTs >= stepIntervalMs) {
          lastStepTs += stepIntervalMs;
          const result = onStep();
          latestMeta = {
            progress: result.progress,
            lba: result.lba,
            speed: result.speed,
            title: result.title,
          };
          if (result.forceFlush) {
            pendingForceFlush = true;
          }
          if (result.done) {
            completed = true;
            onCompleteCb = result.onComplete;
            break;
          }
        }

        if (latestMeta && (completed || pendingForceFlush || now - lastFlushTs >= uiFlushIntervalMs)) {
          lastFlushTs = now;
          pendingForceFlush = false;
          setProgress(latestMeta.progress);
          setCurrentLba(latestMeta.lba);
          setSpeedMbSec(latestMeta.speed);
          if (latestMeta.title !== undefined) {
            setTaskTitle(latestMeta.title);
          }
          syncBuffersToState();
          latestMeta = null;
        }

        if (completed) {
          rafIdRef.current = null;
          onCompleteCb?.();
          return;
        }

        rafIdRef.current = window.requestAnimationFrame(frame);
      };

      rafIdRef.current = window.requestAnimationFrame(frame);
    },
    [stopTaskLoop, syncBuffersToState],
  );

  const selectDrive = useCallback(
    (driveId: string | null) => {
      if (driveId === null) {
        haptics.heavyTap();
      } else {
        haptics.tap();
      }
      stopTaskLoop();
      setRunningMode('idle');
      setDeviceSheetOpen(false);
      setActiveRoute('dashboard');
      setSelectedDriveId(driveId);
      requestAnimationFrame(() => scrollToTop(true));

      const nextDrive = MOCK_DRIVES.find((d) => d.id === driveId) ?? null;
      if (!nextDrive) {
        const emptySectors = buildEmptySectors();
        const emptySpark = buildInitialSparkline(0);
        sectorsBufferRef.current = emptySectors;
        sparkBufferRef.current = emptySpark;
        sparkSeqRef.current = emptySpark.length;
        setTaskTitle('Idle');
        setProgress(0);
        setCurrentLba(0);
        setSpeedMbSec(0);
        setSparkData([...emptySpark]);
        setSectors([...emptySectors]);
        setStatusNotice('USB device disconnected safely (ACTION_USB_DEVICE_DETACHED)');
        return;
      }

      const completedSectors = buildCompletedScanSectors(nextDrive);
      const initialSpark = buildInitialSparkline(nextDrive.nominalReadMbSec);
      sectorsBufferRef.current = completedSectors;
      sparkBufferRef.current = initialSpark;
      sparkSeqRef.current = initialSpark.length;

      setStatusNotice(null);
      setTaskTitle('Surface Scan Complete');
      setProgress(1);
      setCurrentLba(nextDrive.totalBlocks);
      setSpeedMbSec(nextDrive.nominalReadMbSec);
      setSparkData([...initialSpark]);
      setSectors([...completedSectors]);
    },
    [scrollToTop, stopTaskLoop],
  );

  const startSurfaceScan = useCallback(() => {
    if (!activeDrive) return;
    stopTaskLoop();

    const emptySectors = buildEmptySectors();
    sectorsBufferRef.current = emptySectors;
    setActiveRoute('dashboard');
    setStatusNotice(null);
    setRunningMode('scan');
    setTaskTitle('READ(10) Surface Scan');
    setProgress(0);
    setCurrentLba(0);
    setSectors([...emptySectors]);

    let cursor = 0;
    const drive = activeDrive;

    startRafLoop(65, 110, () => {
      cursor += 1;
      const idx = cursor - 1;
      const isBad = drive.simulatedBadIndices.includes(idx);
      const isSlow = drive.simulatedSlowIndices.includes(idx);

      sectorsBufferRef.current[idx] = isBad ? 'bad' : isSlow ? 'slow' : 'ok';

      if (isBad) {
        triggerBadSectorPulse();
      }

      const pct = cursor / TOTAL_CELLS;
      const jitter = Math.sin(cursor * 1.7) * 8.4 + (isBad ? -120 : isSlow ? -55 : 0);
      const nextSpeed = Math.max(4.2, Number((drive.nominalReadMbSec + jitter).toFixed(1)));
      sparkSeqRef.current += 1;
      sparkBufferRef.current = [
        ...sparkBufferRef.current.slice(-7),
        { i: sparkSeqRef.current, mb: nextSpeed },
      ];

      const done = cursor >= TOTAL_CELLS;
      return {
        done,
        forceFlush: isBad,
        progress: pct,
        lba: Math.round(drive.totalBlocks * pct),
        speed: nextSpeed,
        onComplete: () => {
          setRunningMode('idle');
          setTaskTitle('Surface Scan Complete');
          haptics.complete();
        },
      };
    });
  }, [activeDrive, startRafLoop, stopTaskLoop, triggerBadSectorPulse]);

  const startDestructiveRepair = useCallback(() => {
    if (!activeDrive) return;
    stopTaskLoop();
    setActiveRoute('dashboard');
    setStatusNotice(null);
    setRunningMode('repair');
    setTaskTitle('Zero-Fill & VERIFY(10) Repair');
    setProgress(0);

    const badIndices: number[] = [];
    const currentSectors = sectorsBufferRef.current;
    for (let idx = 0; idx < currentSectors.length; idx += 1) {
      if (currentSectors[idx] === 'bad') badIndices.push(idx);
    }

    if (badIndices.length === 0) {
      setRunningMode('idle');
      setTaskTitle('No Bad Sectors to Repair');
      return;
    }

    let step = 0;
    const drive = activeDrive;

    startRafLoop(450, 120, () => {
      const targetIdx = badIndices[step];
      step += 1;

      sectorsBufferRef.current[targetIdx] = 'ok';

      const pct = step / badIndices.length;
      const nextSpeed = Number((drive.nominalReadMbSec * 0.42).toFixed(1));
      sparkSeqRef.current += 1;
      sparkBufferRef.current = [
        ...sparkBufferRef.current.slice(-7),
        { i: sparkSeqRef.current, mb: nextSpeed },
      ];

      const done = step >= badIndices.length;
      return {
        done,
        forceFlush: true,
        progress: pct,
        lba: Math.round((targetIdx / TOTAL_CELLS) * drive.totalBlocks),
        speed: nextSpeed,
        onComplete: () => {
          setRunningMode('idle');
          setTaskTitle('Bad Sectors Reallocated');
          haptics.complete();
          setStatusNotice(
            `Overwrote & verified ${badIndices.length} bad LBA cluster(s). Drive firmware remapped spare sectors.`,
          );
        },
      };
    });
  }, [activeDrive, startRafLoop, stopTaskLoop]);

  const startFormatDrive = useCallback(() => {
    if (!activeDrive) return;
    stopTaskLoop();

    const emptySectors = buildEmptySectors();
    sectorsBufferRef.current = emptySectors;
    setActiveRoute('dashboard');
    setStatusNotice(null);
    setRunningMode('format');
    setProgress(0);
    setSectors([...emptySectors]);

    let step = 0;
    let lastStageIdx = -1;
    let filledCount = 0;
    const drive = activeDrive;

    startRafLoop(90, 140, () => {
      step += 1;
      const pct = step / 25;
      const stageIdx = Math.min(FORMAT_STAGES.length - 1, Math.floor(pct * FORMAT_STAGES.length));
      const stageChanged = stageIdx !== lastStageIdx;
      lastStageIdx = stageIdx;

      const nextSpeed = Number((drive.nominalReadMbSec * 0.65).toFixed(1));
      sparkSeqRef.current += 1;
      sparkBufferRef.current = [
        ...sparkBufferRef.current.slice(-7),
        { i: sparkSeqRef.current, mb: nextSpeed },
      ];

      const targetFill = Math.round(pct * TOTAL_CELLS);
      while (filledCount < targetFill) {
        sectorsBufferRef.current[filledCount] = 'ok';
        filledCount += 1;
      }

      const done = step >= 25;
      return {
        done,
        forceFlush: stageChanged,
        progress: pct,
        lba: done ? drive.totalBlocks : Math.round(drive.totalBlocks * pct * 0.02),
        speed: nextSpeed,
        title: FORMAT_STAGES[stageIdx],
        onComplete: () => {
          setRunningMode('idle');
          setTaskTitle('FAT32 Format Complete');
          haptics.complete();
          setStatusNotice(`Clean MBR + FAT32 volume written to ${drive.productName}.`);
        },
      };
    });
  }, [activeDrive, startRafLoop, stopTaskLoop]);

  const handleStopTask = useCallback(() => {
    haptics.heavyTap();
    stopTaskLoop();
    syncBuffersToState();
    setRunningMode('idle');
    setTaskTitle('Operation Stopped');
  }, [stopTaskLoop, syncBuffersToState]);

  const isRunning = runningMode !== 'idle';
  const isConnected = activeDrive !== null;

  const screenBg = darkMode ? 'bg-[#0B0E14] text-[#F8FAFC]' : 'bg-[#F2F4F8] text-[#0F172A]';
  const cardSurface = darkMode
    ? 'border-[#242D3F] bg-[#131822] text-[#F8FAFC]'
    : 'border-[#DDE3EE] bg-white text-[#0F172A] shadow-[0_2px_10px_-4px_rgba(15,23,42,0.06)]';
  const mutedText = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';

  const routeTitle =
    activeRoute === 'info'
      ? 'USB Drive Info'
      : activeRoute === 'scsi'
        ? 'SCSI Console'
        : activeRoute === 'health'
          ? 'Health Check'
          : 'USB Repair';

  const routeSubtitle =
    activeRoute === 'info'
      ? 'Descriptors'
      : activeRoute === 'scsi'
        ? 'Bulk Transport'
        : activeRoute === 'health'
          ? 'Diagnostics'
          : isConnected
            ? 'OTG Host Ready'
            : 'No Device';

  const ringOffset = RING_CIRCUMFERENCE * (1 - healthPercent / 100);
  const shortBusPath = activeDrive ? activeDrive.devicePath.slice(-7) : '---';

  return (
    <div
      className={`flex min-h-dvh w-full items-center justify-center transition-colors duration-200 md:p-4 ${
        darkMode ? 'bg-[#07090E]' : 'bg-[#E6EAF2]'
      }`}
    >
      {/* Fullscreen native feel on mobile (<md), centered 390x844 phone bezel on desktop (>=md) */}
      <div
        className={`w-full md:w-auto md:rounded-[48px] md:border-[6px] md:p-[10px] md:shadow-[0_24px_64px_rgba(15,23,42,0.22)] ${
          darkMode
            ? 'md:border-[#1E2636] md:bg-[#0D1017]'
            : 'md:border-white md:bg-[#F8FAFC]'
        }`}
      >
        <div
          className={`relative flex h-dvh w-full flex-col overflow-hidden transition-colors duration-200 md:h-[min(844px,calc(100dvh-52px))] md:w-[390px] md:rounded-[36px] ${screenBg}`}
        >
          {/* Android System Status Bar (desktop preview frame) */}
          <div className="relative hidden h-9 shrink-0 items-center justify-between px-6 pt-1 text-[11px] font-medium select-none md:flex">
            <span className="font-mono tabular-nums">00:03</span>
            <div
              className="absolute left-1/2 top-2 h-3.5 w-3.5 -translate-x-1/2 rounded-full bg-black/85 ring-1 ring-black/10"
              aria-hidden="true"
            />
            <div className="flex items-center gap-2 opacity-80">
              <Usb className="h-3.5 w-3.5" />
              <Wifi className="h-3.5 w-3.5" />
              <BatteryFull className="h-4 w-4" />
            </div>
          </div>

          {/* Top App Bar */}
          <header
            className={`flex h-14 shrink-0 items-center justify-between border-b px-3 ${
              darkMode
                ? 'border-[#1E2638] bg-[#0B0E14]'
                : 'border-[#E2E8F0] bg-[#F2F4F8]'
            }`}
          >
            <div className="flex min-w-0 items-center gap-1.5">
              {activeRoute !== 'dashboard' && (
                <button
                  type="button"
                  onClick={() => {
                    haptics.tap();
                    goHomeAndTop();
                  }}
                  aria-label="Back to home"
                  className={`flex h-10 w-10 items-center justify-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                    darkMode ? 'hover:bg-white/10' : 'hover:bg-black/5'
                  }`}
                >
                  <ArrowLeft className="h-[18px] w-[18px]" />
                </button>
              )}
              <div className={activeRoute === 'dashboard' ? 'pl-1.5' : ''}>
                <span className={`block text-[11px] font-medium leading-none ${mutedText}`}>
                  {routeSubtitle}
                </span>
                <h1 className="mt-1 truncate text-[17px] font-bold leading-tight">
                  {routeTitle}
                </h1>
              </div>
            </div>

            <div className="flex items-center gap-1">
              <button
                type="button"
                onClick={toggleHaptics}
                aria-label={hapticsOn ? 'Disable haptic vibration' : 'Enable haptic vibration'}
                aria-pressed={hapticsOn}
                className={`flex h-10 w-10 items-center justify-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                  hapticsOn
                    ? darkMode
                      ? 'bg-[#3B82F6]/15 text-[#60A5FA] hover:bg-[#3B82F6]/25'
                      : 'bg-[#DBEAFE] text-[#2563EB] hover:bg-[#BFDBFE]'
                    : darkMode
                      ? 'text-[#64748B] hover:bg-white/10'
                      : 'text-[#94A3B8] hover:bg-black/5'
                }`}
              >
                <Vibrate className="h-[18px] w-[18px]" />
              </button>
              <button
                type="button"
                onClick={() => {
                  haptics.tap();
                  setDarkMode((prev) => !prev);
                }}
                aria-label={darkMode ? 'Switch to light theme' : 'Switch to dark theme'}
                className={`flex h-10 w-10 items-center justify-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                  darkMode ? 'hover:bg-white/10' : 'hover:bg-black/5'
                }`}
              >
                {darkMode ? <Sun className="h-[18px] w-[18px]" /> : <Moon className="h-[18px] w-[18px]" />}
              </button>
              <button
                type="button"
                onClick={() => {
                  haptics.tap();
                  if (!activeDrive) {
                    openDeviceSheet();
                  } else {
                    setStatusNotice('OTG Mass Storage bus refreshed: endpoint ready.');
                  }
                }}
                aria-label="Refresh USB devices"
                className={`flex h-10 w-10 items-center justify-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                  darkMode ? 'hover:bg-white/10' : 'hover:bg-black/5'
                }`}
              >
                <RefreshCw className="h-[17px] w-[17px]" />
              </button>
            </div>
          </header>

          {/* Scrollable Body */}
          <main
            ref={mainRef}
            onScroll={() => {
              if (!historyArmedRef.current && (mainRef.current?.scrollTop ?? 0) > 24) {
                armBackGuard();
              }
            }}
            className="phone-scroll flex-1 overflow-y-auto px-4 pb-4 pt-3"
          >
            {activeRoute !== 'dashboard' && activeDrive ? (
              <Suspense fallback={<SubViewSkeleton darkMode={darkMode} />}>
                {activeRoute === 'info' && <UsbInfoView drive={activeDrive} darkMode={darkMode} />}
                {activeRoute === 'scsi' && (
                  <ScsiConsoleView drive={activeDrive} darkMode={darkMode} />
                )}
                {activeRoute === 'health' && (
                  <HealthCheckView
                    drive={activeDrive}
                    darkMode={darkMode}
                    onSwitchToSmartDrive={() => {
                      selectDrive('samsung-nvme-1tb');
                      navigateToRoute('health');
                    }}
                  />
                )}
              </Suspense>
            ) : (
              <div className="space-y-3.5">
                {/* 1. Drive Identity & Connection Card */}
                {isConnected && activeDrive ? (
                  <section
                    aria-label="Connected USB device summary"
                    className={`rounded-2xl border p-4 transition-colors ${
                      darkMode
                        ? 'border-[#28354E] bg-[#161E2E] text-[#F8FAFC]'
                        : 'border-[#0F172A] bg-[#0F172A] text-white shadow-[0_10px_24px_-12px_rgba(15,23,42,0.55)]'
                    }`}
                  >
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex min-w-0 items-center gap-2.5">
                        <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[#2563EB]/25 text-[#60A5FA]">
                          <Usb className="h-[17px] w-[17px]" />
                        </div>
                        <div className="min-w-0">
                          <h2 className="truncate text-[14px] font-bold leading-snug text-white">
                            {activeDrive.productName}
                          </h2>
                          <p className="mt-0.5 truncate text-[11px] text-[#94A3B8]">
                            USB Mass Storage · BOT · {activeDrive.partitionScheme}
                          </p>
                        </div>
                      </div>

                      <button
                        type="button"
                        onClick={() => {
                          haptics.tap();
                          openDeviceSheet();
                        }}
                        className="inline-flex min-h-[32px] shrink-0 items-center gap-1 rounded-lg border border-white/15 bg-white/10 px-2 text-[11px] font-semibold text-white transition-colors hover:bg-white/20 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#60A5FA]"
                      >
                        <span>Switch</span>
                        <ChevronDown className="h-3.5 w-3.5" />
                      </button>
                    </div>

                    {/* 3-Column Tabular Hardware Metrics */}
                    <div className="mt-4 grid grid-cols-3 divide-x divide-white/10 border-t border-white/10 pt-3">
                      <div className="pr-2">
                        <span className="block text-[10px] text-[#94A3B8]">Capacity</span>
                        <span className="mt-0.5 block font-mono text-[14px] font-bold tabular-nums text-white">
                          {activeDrive.capacityLabel}
                        </span>
                      </div>
                      <div className="px-2.5">
                        <span className="block text-[10px] text-[#94A3B8]">VID : PID</span>
                        <span className="mt-0.5 block truncate font-mono text-[12px] font-semibold tabular-nums text-white">
                          {activeDrive.vendorIdHex.replace('0x', '')}:
                          {activeDrive.productIdHex.replace('0x', '')}
                        </span>
                      </div>
                      <div className="pl-2.5">
                        <span className="block text-[10px] text-[#94A3B8]">Bus Node</span>
                        <span className="mt-0.5 block font-mono text-[12px] font-semibold tabular-nums text-white">
                          {shortBusPath}
                        </span>
                      </div>
                    </div>

                    <div className="mt-3 flex items-center justify-between border-t border-white/10 pt-2.5">
                      <span className="font-mono text-[11px] text-[#34D399]">
                        Attached · {activeDrive.blockSize}B sectors
                      </span>
                      <button
                        type="button"
                        onClick={() => selectDrive(null)}
                        className="min-h-[30px] rounded-lg bg-white/10 px-3 text-[11px] font-semibold text-white transition-colors hover:bg-white/20 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#60A5FA]"
                      >
                        Eject
                      </button>
                    </div>
                  </section>
                ) : (
                  <section
                    aria-label="No USB device attached"
                    className={`rounded-2xl border border-dashed p-5 text-center ${
                      darkMode
                        ? 'border-[#2E3A52] bg-[#131822] text-[#F8FAFC]'
                        : 'border-[#CBD5E1] bg-white text-[#0F172A]'
                    }`}
                  >
                    <div
                      className={`mx-auto flex h-11 w-11 items-center justify-center rounded-xl ${
                        darkMode ? 'bg-[#1D2638] text-[#60A5FA]' : 'bg-[#EFF6FF] text-[#2563EB]'
                      }`}
                    >
                      <Usb className="h-5 w-5" />
                    </div>
                    <h2 className="mt-3 text-[15px] font-bold">No USB Drive Attached</h2>
                    <p className={`mt-1 text-[12px] leading-relaxed ${mutedText}`}>
                      Attach an OTG flash drive or NVMe bridge to run sector scans, SCSI checks, or
                      S.M.A.R.T. diagnostics.
                    </p>
                    <button
                      type="button"
                      onClick={() => {
                        haptics.tap();
                        openDeviceSheet();
                      }}
                      className="mt-3.5 inline-flex min-h-[42px] items-center justify-center gap-1.5 rounded-xl bg-[#2563EB] px-4 text-[12px] font-semibold text-white transition-colors hover:bg-[#1D4ED8] active:scale-[0.98] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6]"
                    >
                      <Usb className="h-4 w-4" />
                      <span>Attach OTG USB Drive</span>
                    </button>
                  </section>
                )}

                {statusNotice && (
                  <div
                    className={`flex items-center justify-between gap-2 rounded-xl border px-3.5 py-2.5 text-[12px] ${cardSurface}`}
                  >
                    <span className="leading-snug">{statusNotice}</span>
                    <button
                      type="button"
                      onClick={() => {
                        haptics.tap();
                        setStatusNotice(null);
                      }}
                      aria-label="Dismiss message"
                      className={`flex h-7 w-7 shrink-0 items-center justify-center rounded-full ${mutedText} ${
                        darkMode ? 'hover:bg-white/10' : 'hover:bg-black/5'
                      }`}
                    >
                      <X className="h-3.5 w-3.5" />
                    </button>
                  </div>
                )}

                {/* 2. Unified Live Task & Telemetry Card */}
                <section
                  aria-label="Current task and drive telemetry"
                  className={`rounded-2xl border p-4 transition-colors ${cardSurface} ${
                    badSectorFlash ? 'border-[#EF4444] ring-1 ring-[#EF4444]/60' : ''
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="truncate text-[13px] font-semibold">{taskTitle}</span>
                    <span
                      className={`shrink-0 font-mono text-[13px] font-bold tabular-nums ${
                        runningMode === 'format' || runningMode === 'repair'
                          ? 'text-[#EF4444]'
                          : darkMode
                            ? 'text-[#60A5FA]'
                            : 'text-[#2563EB]'
                      }`}
                    >
                      {(progress * 100).toFixed(0)}%
                    </span>
                  </div>

                  <div className="mt-2 flex items-center gap-3">
                    <span className={`shrink-0 font-mono text-[11px] tabular-nums ${mutedText}`}>
                      {currentLba.toLocaleString()} LBA
                    </span>
                    <div
                      className={`h-2 flex-1 overflow-hidden rounded-full ${
                        darkMode ? 'bg-[#1E2638]' : 'bg-[#E2E8F0]'
                      }`}
                    >
                      <div
                        className={`h-full rounded-full transition-all duration-150 ${
                          runningMode === 'format' || runningMode === 'repair'
                            ? 'bg-[#EF4444]'
                            : darkMode
                              ? 'bg-[#3B82F6]'
                              : 'bg-[#2563EB]'
                        }`}
                        style={{
                          width: `${
                            progress === 0 ? 0 : Math.min(100, Math.max(4, progress * 100))
                          }%`,
                        }}
                      />
                    </div>
                  </div>

                  {/* Telemetry Split Row */}
                  <div
                    className={`mt-3.5 grid grid-cols-2 gap-3 border-t pt-3.5 ${
                      darkMode ? 'border-[#242D3F]' : 'border-[#E2E8F0]'
                    }`}
                  >
                    {/* Surface Health Ring */}
                    <div className="flex items-center gap-2.5">
                      <div className="relative h-12 w-12 shrink-0">
                        <svg className="h-12 w-12 -rotate-90" viewBox="0 0 48 48">
                          <circle
                            cx="24"
                            cy="24"
                            r={RING_RADIUS}
                            fill="none"
                            stroke={darkMode ? '#1E2638' : '#E2E8F0'}
                            strokeWidth="4.5"
                          />
                          <circle
                            cx="24"
                            cy="24"
                            r={RING_RADIUS}
                            fill="none"
                            stroke={errorCount > 0 ? '#F59E0B' : '#10B981'}
                            strokeWidth="4.5"
                            strokeLinecap="round"
                            strokeDasharray={RING_CIRCUMFERENCE}
                            strokeDashoffset={ringOffset}
                            className="transition-all duration-200"
                          />
                        </svg>
                        <span className="absolute inset-0 flex items-center justify-center font-mono text-[11px] font-bold tabular-nums">
                          {healthPercent}%
                        </span>
                      </div>
                      <div className="min-w-0">
                        <span className={`block text-[11px] font-medium ${mutedText}`}>
                          Surface
                        </span>
                        <span
                          className={`block font-mono text-[13px] font-bold tabular-nums ${
                            errorCount > 0 ? 'text-[#EF4444]' : ''
                          }`}
                        >
                          {errorCount} bad
                        </span>
                        <span className={`block truncate text-[10px] ${mutedText}`}>
                          {scannedCount}% mapped
                        </span>
                      </div>
                    </div>

                    {/* Throughput Sparkline */}
                    <div
                      className={`border-l pl-3 ${
                        darkMode ? 'border-[#242D3F]' : 'border-[#E2E8F0]'
                      }`}
                    >
                      <div className="flex items-baseline justify-between gap-1">
                        <span className={`text-[11px] font-medium ${mutedText}`}>Speed</span>
                        <span className="font-mono text-[13px] font-bold tabular-nums">
                          {speedMbSec.toFixed(1)}
                          <span className={`ml-0.5 text-[10px] font-medium ${mutedText}`}>
                            MB/s
                          </span>
                        </span>
                      </div>
                      <div className="mt-1.5 h-8 w-full">
                        <MiniSpeedSparkline data={sparkData} darkMode={darkMode} />
                      </div>
                    </div>
                  </div>
                </section>

                {/* 3. Primary Drive Operations + Tool Shortcuts */}
                <section aria-label="Drive operations and tools" className="space-y-2.5">
                  <div className="grid grid-cols-2 gap-2.5">
                    <button
                      type="button"
                      disabled={!isConnected || isRunning}
                      onClick={() => {
                        haptics.tap();
                        startSurfaceScan();
                      }}
                      className={`flex min-h-[46px] items-center justify-center gap-2 rounded-xl border px-3 text-[13px] font-semibold transition-all focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                        !isConnected || isRunning
                          ? darkMode
                            ? 'cursor-not-allowed border-[#242D3F] bg-[#131822] text-[#64748B]'
                            : 'cursor-not-allowed border-[#DDE3EE] bg-white text-[#94A3B8]'
                          : 'border-transparent bg-[#2563EB] text-white hover:bg-[#1D4ED8] active:scale-[0.98]'
                      }`}
                    >
                      <Search className="h-4 w-4 shrink-0" />
                      <span>Scan Surface</span>
                    </button>

                    <button
                      type="button"
                      disabled={!isConnected || isRunning}
                      onClick={() => {
                        haptics.heavyTap();
                        startFormatDrive();
                      }}
                      className={`flex min-h-[46px] items-center justify-center gap-2 rounded-xl border px-3 text-[13px] font-semibold transition-all focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#EF4444] ${
                        !isConnected || isRunning
                          ? darkMode
                            ? 'cursor-not-allowed border-[#242D3F] bg-[#131822] text-[#64748B]'
                            : 'cursor-not-allowed border-[#DDE3EE] bg-white text-[#94A3B8]'
                          : darkMode
                            ? 'border-[#7F1D1D] bg-[#450A0A]/50 text-[#FCA5A5] hover:bg-[#7F1D1D]/50 active:scale-[0.98]'
                            : 'border-[#FECACA] bg-[#FEF2F2] text-[#DC2626] hover:bg-[#FEE2E2] active:scale-[0.98]'
                      }`}
                    >
                      <Trash2 className="h-4 w-4 shrink-0" />
                      <span>Format Drive</span>
                    </button>
                  </div>

                  <div className="grid grid-cols-3 gap-2">
                    {TOOL_SHORTCUTS.map((tool) => {
                      const Icon = tool.icon;
                      const disabled = !isConnected || isRunning;
                      return (
                        <button
                          key={tool.id}
                          type="button"
                          disabled={disabled}
                          onMouseEnter={prefetchSubViews}
                          onFocus={prefetchSubViews}
                          onClick={() => {
                            haptics.tap();
                            navigateToRoute(tool.id);
                          }}
                          className={`flex min-h-[42px] items-center justify-center gap-1.5 rounded-xl border px-2 text-[12px] font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                            disabled
                              ? 'cursor-not-allowed opacity-45'
                              : 'active:scale-[0.98]'
                          } ${
                            darkMode
                              ? 'border-[#242D3F] bg-[#131822] text-[#E2E8F0] hover:border-[#60A5FA]/50'
                              : 'border-[#DDE3EE] bg-white text-[#0F172A] hover:border-[#2563EB]/50'
                          }`}
                        >
                          <Icon
                            className={`h-3.5 w-3.5 shrink-0 ${
                              darkMode ? 'text-[#60A5FA]' : 'text-[#2563EB]'
                            }`}
                          />
                          <span className="truncate">{tool.label}</span>
                        </button>
                      );
                    })}
                  </div>
                </section>

                {/* 4. Sector Surface Map Card */}
                <section
                  aria-label="Disk surface sector grid"
                  className={`rounded-2xl border p-4 transition-colors ${cardSurface} ${
                    badSectorFlash ? 'border-[#EF4444]' : ''
                  }`}
                >
                  <SectorGrid
                    sectors={sectors}
                    totalBlocks={activeDrive?.totalBlocks ?? 250085376}
                    darkMode={darkMode}
                  />

                  {isRunning && (
                    <button
                      type="button"
                      onClick={handleStopTask}
                      className={`mt-3 min-h-[42px] w-full rounded-xl border text-[12px] font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                        darkMode
                          ? 'border-[#242D3F] bg-[#0E131D] hover:bg-white/5'
                          : 'border-[#DDE3EE] bg-[#F8FAFC] hover:bg-[#E2E8F0]/60'
                      }`}
                    >
                      Stop Operation
                    </button>
                  )}

                  {!isRunning && isConnected && errorCount > 0 && (
                    <button
                      type="button"
                      onClick={() => {
                        haptics.heavyTap();
                        startDestructiveRepair();
                      }}
                      className="mt-3 flex min-h-[42px] w-full items-center justify-center gap-1.5 rounded-xl bg-[#DC2626] px-3 text-[12px] font-semibold text-white transition-colors hover:bg-[#B91C1C] active:scale-[0.98] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#EF4444]"
                    >
                      <AlertTriangle className="h-4 w-4 shrink-0" />
                      <span>Repair {errorCount} Bad Sector(s)</span>
                    </button>
                  )}
                </section>
              </div>
            )}
          </main>

          {/* Android Bottom Navigation Bar */}
          <nav
            aria-label="Primary navigation"
            className={`grid h-16 shrink-0 grid-cols-4 border-t px-2 ${
              darkMode
                ? 'border-[#1E2638] bg-[#0E131D]'
                : 'border-[#E2E8F0] bg-white'
            }`}
          >
            {BOTTOM_TABS.map((tab) => {
              const Icon = tab.icon;
              const active = activeRoute === tab.id;
              const disabled = tab.id !== 'dashboard' && !activeDrive;
              return (
                <button
                  key={tab.id}
                  type="button"
                  disabled={disabled}
                  onMouseEnter={tab.id !== 'dashboard' ? prefetchSubViews : undefined}
                  onFocus={tab.id !== 'dashboard' ? prefetchSubViews : undefined}
                  onClick={() => {
                    haptics.tap();
                    navigateToRoute(tab.id);
                  }}
                  aria-current={active ? 'page' : undefined}
                  className={`flex flex-col items-center justify-center gap-1 rounded-xl transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                    disabled
                      ? 'cursor-not-allowed opacity-35'
                      : active
                        ? darkMode
                          ? 'text-[#60A5FA]'
                          : 'text-[#2563EB]'
                        : `${mutedText} hover:opacity-85`
                  }`}
                >
                  <div
                    className={`flex h-7 w-13 items-center justify-center rounded-full transition-colors ${
                      active
                        ? darkMode
                          ? 'bg-[#3B82F6]/20'
                          : 'bg-[#DBEAFE]'
                        : ''
                    }`}
                  >
                    <Icon className="h-[17px] w-[17px]" />
                  </div>
                  <span className={`text-[11px] leading-none ${active ? 'font-semibold' : 'font-medium'}`}>
                    {tab.label}
                  </span>
                </button>
              );
            })}
          </nav>

          {/* Android Gesture Navigation Pill (desktop phone frame) */}
          <div
            className={`hidden h-5 shrink-0 items-center justify-center md:flex ${
              darkMode ? 'bg-[#0E131D]' : 'bg-white'
            }`}
          >
            <div
              className={`h-1 w-28 rounded-full ${darkMode ? 'bg-white/25' : 'bg-black/20'}`}
            />
          </div>

          {/* In-App Bottom Sheet for Switching / Detaching OTG Drives */}
          {deviceSheetOpen && (
            <div
              className="absolute inset-0 z-40 flex items-end bg-black/55"
              onClick={() => {
                haptics.tap();
                setDeviceSheetOpen(false);
              }}
              role="dialog"
              aria-modal="true"
              aria-label="Select OTG USB Device"
            >
              <div
                onClick={(e) => e.stopPropagation()}
                className={`w-full rounded-t-[28px] border-t p-4 pb-6 shadow-2xl ${
                  darkMode
                    ? 'border-[#242D3F] bg-[#131822] text-[#F8FAFC]'
                    : 'border-[#DDE3EE] bg-white text-[#0F172A]'
                }`}
              >
                <div
                  className={`mx-auto mb-3 h-1 w-10 rounded-full ${
                    darkMode ? 'bg-white/20' : 'bg-[#CBD5E1]'
                  }`}
                />
                <div className="mb-3 flex items-center justify-between">
                  <h2 className="text-[15px] font-semibold">Select OTG Mass Storage</h2>
                  <button
                    type="button"
                    onClick={() => {
                      haptics.tap();
                      setDeviceSheetOpen(false);
                    }}
                    aria-label="Close sheet"
                    className={`flex h-9 w-9 items-center justify-center rounded-full focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                      darkMode ? 'hover:bg-white/10' : 'hover:bg-black/5'
                    }`}
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>

                <div className="space-y-2.5">
                  {MOCK_DRIVES.map((drive) => {
                    const active = selectedDriveId === drive.id;
                    return (
                      <button
                        key={drive.id}
                        type="button"
                        onClick={() => selectDrive(drive.id)}
                        className={`flex min-h-[60px] w-full items-center gap-3 rounded-2xl border px-3.5 py-2.5 text-left transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                          active
                            ? darkMode
                              ? 'border-[#60A5FA] bg-[#1D283A]'
                              : 'border-[#2563EB] bg-[#EFF6FF]'
                            : darkMode
                              ? 'border-[#242D3F] bg-[#0E131D] hover:border-[#60A5FA]/50'
                              : 'border-[#DDE3EE] bg-[#F8FAFC] hover:border-[#2563EB]/50'
                        }`}
                      >
                        <div
                          className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-xl ${
                            active
                              ? 'bg-[#2563EB] text-white'
                              : darkMode
                                ? 'bg-[#1D2638] text-[#60A5FA]'
                                : 'bg-[#E2E8F0] text-[#475569]'
                          }`}
                        >
                          <HardDrive className="h-4 w-4" />
                        </div>
                        <div className="min-w-0 flex-1">
                          <span className="block truncate text-[13px] font-semibold">
                            {drive.productName}
                          </span>
                          <span className={`block font-mono text-[11px] tabular-nums ${mutedText}`}>
                            {drive.capacityLabel} · {drive.partitionScheme} ·{' '}
                            {drive.supportsSatSmart ? 'SAT S.M.A.R.T.' : 'USB Flash'}
                          </span>
                        </div>
                        {active && (
                          <span
                            className={`shrink-0 text-[11px] font-semibold ${
                              darkMode ? 'text-[#60A5FA]' : 'text-[#2563EB]'
                            }`}
                          >
                            Active
                          </span>
                        )}
                      </button>
                    );
                  })}

                  <button
                    type="button"
                    onClick={() => selectDrive(null)}
                    className={`flex min-h-[44px] w-full items-center justify-center gap-2 rounded-2xl border px-3 text-[12px] font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                      darkMode
                        ? 'border-[#242D3F] text-[#94A3B8] hover:bg-white/5 hover:text-white'
                        : 'border-[#DDE3EE] text-[#64748B] hover:bg-[#F8FAFC] hover:text-[#0F172A]'
                    }`}
                  >
                    <X className="h-3.5 w-3.5" />
                    Detach USB Device (Offline)
                  </button>
                </div>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
