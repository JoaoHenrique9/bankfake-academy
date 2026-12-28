// Espelha os contratos do ops-control (ver a tabela de contratos do plano da Fase 2).

export type Layer = 'CONTAINER' | 'NETWORK' | 'JVM' | 'ENDPOINT';
export type Profile = 'lite' | 'full';
export type FaultState =
  | 'INJECTING'
  | 'ACTIVE'
  | 'CORRECTING'
  | 'RECOVERED'
  | 'RECOVERY_TIMEOUT'
  | 'FAILED';
export type Direction = 'INBOUND' | 'OUTBOUND';
export type RuleType = 'STATUS' | 'LATENCY' | 'TIMEOUT' | 'EXCEPTION' | 'SLOW_BODY';

export interface FaultParam {
  name: string;
  label: string;
  default: string;
}

export interface FaultDescriptor {
  id: string;
  name: string;
  description: string;
  layer: Layer;
  minProfile: Profile;
  available: boolean;
  unavailableReason: string | null;
  params: FaultParam[];
}

export interface RecoveryCheck {
  name: string;
  ok: boolean;
  value: string;
}

export interface ActiveFault {
  id: string;
  faultId: string;
  params: Record<string, string>;
  startedAt: string;
  expiresAt: string | null;
  state: FaultState;
  recovery: { checks: RecoveryCheck[] };
}

export interface EndpointRule {
  id?: string;
  direction: Direction;
  method: string | null;
  target: string;
  type: RuleType;
  percent: number;
  status: number;
  latencyMs: number;
  jitterMs: number;
  expiresAt?: string | null;
}

export type FaultEventType =
  | 'fault.injected'
  | 'fault.correcting'
  | 'fault.recovered'
  | 'fault.recovery_timeout'
  | 'fault.failed';

// Contratos da Fase 3 (Mission Control, Load Generator e Developer Portal).

export type ComponentStatus = 'UP' | 'DEGRADED' | 'DOWN' | 'UNKNOWN' | 'BLOCKED';

export interface OverviewComponent {
  id: string;
  name: string;
  status: ComponentStatus;
  reasons: string[];
  cpuPercent: number | null;
  memoryMb: number | null;
  memoryLimitMb: number | null;
  rps: number | null;
  errorRatio: number | null;
  p99Ms: number | null;
}

export interface OverviewAlert {
  name: string;
  family: string | null;
  severity: string | null;
  state: string;
  component: string | null;
  summary: string;
  activeAt: string | null;
}

export interface Overview {
  profile: Profile;
  generatedAt: string;
  prometheusAvailable: boolean;
  dockerAvailable: boolean;
  components: OverviewComponent[];
  alerts: OverviewAlert[];
  incidents: ActiveFault[];
}

export interface PortalService {
  id: string;
  name: string;
  description: string;
  swaggerUrl: string;
  openApiUrl: string;
  available: boolean;
  unavailableReason: string | null;
}

export interface Portal {
  profile: Profile;
  grafanaUrl: string;
  services: PortalService[];
}

export type LoadPattern = 'CONSTANT' | 'RAMP' | 'BURST';
export type LoadOperation = 'balance' | 'transfer' | 'interbank' | 'statement' | 'notification';
export type LoadMix = Record<LoadOperation, number>;

export interface LoadConfig {
  pattern: LoadPattern;
  rps: number;
  peakRps: number;
  users: number;
  durationSeconds: number;
  mix: LoadMix;
  baseLatencyMs: number;
  baseErrorPercent: number;
  businessErrorPercent: number;
}

export interface LoadTick {
  second: number;
  targetRps: number;
  achievedRps: number;
  errorRps: number;
  inFlight: number;
  p50Ms: number | null;
  p95Ms: number | null;
  p99Ms: number | null;
}

export interface LoadStatus {
  id: string;
  state: 'STARTING' | 'RUNNING' | 'FINISHED' | 'STOPPED';
  config: LoadConfig;
  startedAt: string;
  endsAt: string;
  totals: {
    sent: number;
    dropped: number;
    byStatus: Record<string, number>;
    p50Ms: number | null;
    p95Ms: number | null;
    p99Ms: number | null;
  };
  series: LoadTick[];
}
