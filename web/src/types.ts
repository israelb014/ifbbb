export type Params = Record<string, string>;
export interface Conditions {
  hoursFrom?: string | null; hoursTo?: string | null; weekdays?: number[] | null;
  wifiSsid?: string | null; batteryAbove?: number | null; cooldownMin?: number | null;
}
export interface Step { type: string; params: Params }
export interface Rule {
  id: string; name: string; enabled: boolean;
  trigger: Step; conditions: Conditions; actions: Step[];
  createdAt: number; updatedAt: number; lastRunAt: number | null; runCount: number;
}
export interface ButtonRef { id: string; name: string }
export interface RulesEnvelope { v: 2; type: 'rules'; id: string; ts: number; from?: string; rules: Rule[]; buttons: ButtonRef[] }
export interface HistoryEntry {
  id: string; ts: number; ruleId: string; ruleName: string; device: string;
  trigger: string; triggerLabel: string; actions: string[]; ok: boolean; error: string | null; test?: boolean;
  /** local only: derived from a "fire" event */
  fire?: boolean;
}
export interface Field {
  key: string; label: string; type: string; default?: string; options?: [string, string][];
  showIf?: string; optional?: boolean; ingredients?: boolean;
}
export interface Category { id: string; label: string; color: string; icon: string }
export interface TriggerDef {
  id: string; cat: string; where: 'phone' | 'cloud'; label: string; desc?: string;
  fields: Field[]; ingredients: [string, string][]; permissions?: string[];
}
export interface ActionDef { id: string; cat: string; label: string; desc?: string; cloud?: boolean; fields: Field[]; permissions?: string[] }
export interface Template { id: string; name: string; desc: string; rule: { name: string; trigger: Step; conditions: Conditions; actions: Step[] } }
