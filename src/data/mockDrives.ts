export type SectorState = 'unscanned' | 'ok' | 'slow' | 'bad';

export interface PartitionEntry {
  index: number;
  name: string;
  typeLabel: string;
  startLba: number;
  sectorCount: number;
  sizeLabel: string;
}

export interface SmartAttribute {
  id: string;
  name: string;
  value: number;
  worst: number;
  threshold: number;
  raw: string;
  status: 'ok' | 'warn';
}

export interface SmartHistoryPoint {
  label: string;
  poh: number;
  reallocated: number;
  pending: number;
  temperature: number;
  wearPercent: number;
}

export interface FlashZonePoint {
  zone: string;
  readMbSec: number;
  errors: number;
}

export interface MockUsbDrive {
  id: string;
  productName: string;
  manufacturer: string;
  devicePath: string;
  vendorIdHex: string;
  productIdHex: string;
  serial: string;
  blockSize: number;
  totalBlocks: number;
  capacityLabel: string;
  maxPacketIn: number;
  maxPacketOut: number;
  partitionScheme: 'GPT' | 'MBR';
  diskGuid?: string;
  partitions: PartitionEntry[];
  supportsSatSmart: boolean;
  smartAttributes: SmartAttribute[];
  smartHistory: SmartHistoryPoint[];
  flashZoneProfile: FlashZonePoint[];
  nominalReadMbSec: number;
  simulatedBadIndices: number[];
  simulatedSlowIndices: number[];
}

export const MOCK_DRIVES: MockUsbDrive[] = [
  {
    id: 'sandisk-128',
    productName: 'SanDisk Extreme PRO 128GB',
    manufacturer: 'SanDisk Corp.',
    devicePath: '/dev/bus/usb/002/004',
    vendorIdHex: '0x0781',
    productIdHex: '0x5588',
    serial: '4C530001180924115282',
    blockSize: 512,
    totalBlocks: 250085376,
    capacityLabel: '119.24 GB',
    maxPacketIn: 512,
    maxPacketOut: 512,
    partitionScheme: 'MBR',
    partitions: [
      {
        index: 1,
        name: 'Partition 1',
        typeLabel: 'FAT32 LBA (0x0C)',
        startLba: 2048,
        sectorCount: 250083328,
        sizeLabel: '119.24 GB',
      },
    ],
    supportsSatSmart: false,
    smartAttributes: [],
    smartHistory: [],
    flashZoneProfile: [
      { zone: '0%', readMbSec: 186, errors: 0 },
      { zone: '20%', readMbSec: 179, errors: 2 },
      { zone: '40%', readMbSec: 185, errors: 0 },
      { zone: '60%', readMbSec: 142, errors: 1 },
      { zone: '80%', readMbSec: 128, errors: 1 },
      { zone: '100%', readMbSec: 181, errors: 0 },
    ],
    nominalReadMbSec: 184.6,
    simulatedBadIndices: [23, 24, 67, 81],
    simulatedSlowIndices: [14, 22, 49, 66, 68],
  },
  {
    id: 'samsung-nvme-1tb',
    productName: 'Samsung 980 NVMe Bridge',
    manufacturer: 'Realtek RTL9210B',
    devicePath: '/dev/bus/usb/002/007',
    vendorIdHex: '0x0BDA',
    productIdHex: '0x9210',
    serial: 'S649NX0T418922A',
    blockSize: 512,
    totalBlocks: 1953525168,
    capacityLabel: '931.51 GB',
    maxPacketIn: 1024,
    maxPacketOut: 1024,
    partitionScheme: 'GPT',
    diskGuid: '7F4A92C1-4D8B-4A10-9F02-8C2E41D6B09A',
    partitions: [
      {
        index: 1,
        name: 'EFI System',
        typeLabel: 'EFI System',
        startLba: 2048,
        sectorCount: 532480,
        sizeLabel: '260.00 MB',
      },
      {
        index: 2,
        name: 'Backup_Data',
        typeLabel: 'Basic Data (FAT/exFAT/NTFS)',
        startLba: 534528,
        sectorCount: 1952988640,
        sizeLabel: '931.26 GB',
      },
    ],
    supportsSatSmart: true,
    smartAttributes: [
      { id: '0x05', name: 'Reallocated Sectors', value: 100, worst: 100, threshold: 10, raw: '2', status: 'warn' },
      { id: '0x09', name: 'Power-On Hours', value: 98, worst: 98, threshold: 0, raw: '1,428 h', status: 'ok' },
      { id: '0xC2', name: 'Temperature', value: 64, worst: 52, threshold: 0, raw: '36 °C', status: 'ok' },
      { id: '0xC5', name: 'Current Pending Sector', value: 100, worst: 100, threshold: 0, raw: '1', status: 'warn' },
      { id: '0xE7', name: 'SSD Wear Leveling', value: 96, worst: 96, threshold: 10, raw: '4% used', status: 'ok' },
    ],
    smartHistory: [
      { label: 'Jun', poh: 310, reallocated: 0, pending: 0, temperature: 31, wearPercent: 1 },
      { label: 'Jul', poh: 540, reallocated: 0, pending: 0, temperature: 34, wearPercent: 2 },
      { label: 'Aug', poh: 790, reallocated: 1, pending: 0, temperature: 41, wearPercent: 2 },
      { label: 'Sep', poh: 1020, reallocated: 1, pending: 1, temperature: 38, wearPercent: 3 },
      { label: 'Oct', poh: 1240, reallocated: 2, pending: 1, temperature: 35, wearPercent: 4 },
      { label: 'Nov', poh: 1428, reallocated: 2, pending: 1, temperature: 36, wearPercent: 4 },
    ],
    flashZoneProfile: [],
    nominalReadMbSec: 342.4,
    simulatedBadIndices: [58],
    simulatedSlowIndices: [57, 59],
  },
];

export interface ScsiLogEntry {
  id: number;
  command: string;
  cdbHex: string;
  cswStatus: 'PASSED (0x00)' | 'CHECK CONDITION (0x01)';
  rawHex: string;
  parsed: string;
  timestamp: string;
}

export function runSimulatedScsiCommand(
  cmd: 'INQUIRY' | 'TUR' | 'READ_CAP' | 'REQ_SENSE',
  drive: MockUsbDrive,
  seqId: number,
): ScsiLogEntry {
  const now = new Date();
  const timestamp = now.toTimeString().slice(0, 8);

  switch (cmd) {
    case 'INQUIRY':
      return {
        id: seqId,
        command: 'INQUIRY (0x12)',
        cdbHex: '12 00 00 00 24 00',
        cswStatus: 'PASSED (0x00)',
        rawHex: '00 80 06 02 1F 00 00 00 53 61 6E 44 69 73 6B 20',
        parsed: `Direct-Access Block Device · Removable · Vendor: ${drive.manufacturer} · Product: ${drive.productName}`,
        timestamp,
      };
    case 'TUR':
      return {
        id: seqId,
        command: 'TEST UNIT READY (0x00)',
        cdbHex: '00 00 00 00 00 00',
        cswStatus: 'PASSED (0x00)',
        rawHex: '55 53 42 53 01 00 00 00 00 00 00 00 00',
        parsed: 'Media Ready · CSW Tag Matched · Residue: 0 bytes',
        timestamp,
      };
    case 'READ_CAP': {
      const lastLbaHex = (drive.totalBlocks - 1).toString(16).toUpperCase().padStart(8, '0');
      const blkHex = drive.blockSize.toString(16).toUpperCase().padStart(8, '0');
      return {
        id: seqId,
        command: 'READ CAPACITY(10) (0x25)',
        cdbHex: '25 00 00 00 00 00 00 00 00 00',
        cswStatus: 'PASSED (0x00)',
        rawHex: `${lastLbaHex.match(/.{2}/g)?.join(' ')} ${blkHex.match(/.{2}/g)?.join(' ')}`,
        parsed: `Last LBA: ${(drive.totalBlocks - 1).toLocaleString()} · Block: ${drive.blockSize} B · Total: ${drive.capacityLabel}`,
        timestamp,
      };
    }
    case 'REQ_SENSE':
      return {
        id: seqId,
        command: 'REQUEST SENSE (0x03)',
        cdbHex: '03 00 00 00 12 00',
        cswStatus: 'PASSED (0x00)',
        rawHex: '70 00 00 00 00 00 00 0A 00 00 00 00 00 00 00 00 00 00',
        parsed: 'Sense Key: 0x00 (NO SENSE) · ASC: 0x00 · ASCQ: 0x00',
        timestamp,
      };
  }
}
