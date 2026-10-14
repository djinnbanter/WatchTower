export const LOADER_IDS = new Set(['minecraft', 'neoforge', 'forge']);

export type PackGraphNode = {
  id: string;
  display_name: string;
  version?: string;
  side_score?: string;
  disabled: boolean;
  ghost: boolean;
  is_mcreator?: boolean;
  loader_hint?: string | null;
  modrinth_icon_url?: string;
  logo_path?: string;
  logo_w?: number;
  logo_h?: number;
  modrinth_categories?: string[];
  world_risk?: Record<string, unknown>;
};

export type PackGraphEdge = {
  from: string;
  to: string;
  mandatory: boolean;
};

export type PackGraph = {
  nodes: PackGraphNode[];
  edges: PackGraphEdge[];
};
