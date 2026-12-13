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
