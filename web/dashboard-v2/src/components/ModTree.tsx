import { useNav } from '@/nav';
import { Plate } from './Plate';
import { MetaButton } from '@/components/ui/desk';

/** Held back while the pack map is still in development. The map code stays in the tree. */
export function ModTree() {
  const { setPage } = useNav();

  return (
    <div
      id="main"
      className="flex min-h-0 flex-1 items-center justify-center bg-[color:var(--wt-bg0)] p-6"
    >
      <Plate className="max-w-md space-y-3 p-5">
        <p className="m-0 font-mono text-[0.62rem] font-bold uppercase tracking-wider text-[color:var(--wt-warn)]">
          In development
        </p>
        <h1 className="m-0 font-mono text-sm font-bold text-foreground">Mod Tree</h1>
        <p className="m-0 font-mono text-xs leading-relaxed text-[color:var(--wt-text-low)]">
          A map of the pack is in the works. It will show which mods sit on which, and which ones
          are shared libraries. It is not ready to use yet.
        </p>
        <MetaButton type="button" className="px-3 py-1.5 text-xs font-bold" onClick={() => setPage('mods')}>
          Back to Mods
        </MetaButton>
      </Plate>
    </div>
  );
}
