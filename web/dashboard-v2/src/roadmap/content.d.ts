export type RoadmapItem = { title: string; body: string };
export type RoadmapGroup = { theme: string; note: string | null; items: RoadmapItem[] };
export type RoadmapPair = { weDont: string; useInstead: string };
export type RoadmapBundle = {
  version: 1;
  howToRead: { section: string; meaning: string }[];
  worksToday: RoadmapItem[];
  comingNext: RoadmapGroup[];
  laterLead: string | null;
  laterBetsLead: string | null;
  later: RoadmapItem[];
  notOurJob: RoadmapPair[];
  promises: RoadmapItem[];
};

declare module '@/roadmap/content.js' {
  export const ROADMAP: RoadmapBundle;
}

declare module './content.js' {
  export const ROADMAP: RoadmapBundle;
}
