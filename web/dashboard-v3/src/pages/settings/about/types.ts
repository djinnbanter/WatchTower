import type { ReactNode } from 'react';

/** What AboutPanel works out and hands to AboutCards. */
export type AboutParts = {
  version: string;
  checking: boolean;
  /** The WatchTower release sentence. */
  updateLine: string;
  /** Check now for a new WatchTower release. The rulebook card has its own. */
  checkButton: ReactNode;
  rulebook: ReactNode;
  facts: Array<{ k: string; v: string }>;
  bind: { show: boolean; text: string; href: string };
  /** Owner only: Run setup again with its error line. Null for everyone else. */
  setupAgain: ReactNode | null;
  /** The privacy paragraph and the source links. */
  footer: ReactNode;
};
