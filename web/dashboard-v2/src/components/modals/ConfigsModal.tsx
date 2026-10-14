import { useState } from 'react';
import { Plate } from '../Plate';
import { MetaButton } from '@/components/ui/desk';
import {
  Dialog,
  DialogContent,
  DialogTitle,
} from '@/components/ui/dialog';
import {
  FileCode,
  Save,
  RotateCcw,
  Eye,
  Edit3,
  CheckCircle2,
} from 'lucide-react';
import { cn } from '@/lib/utils';

export function ConfigsModal({
  open,
  onOpenChange,
  modId = 'jei',
  configName = 'jei-server.toml',
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  modId?: string;
  configName?: string;
}) {
  const [mode, setMode] = useState<'form' | 'raw' | 'diff'>('form');
  const [rawToml, setRawToml] = useState<string>(`[cheatMode]
# Set cheat mode enabled for all players with OP level 2
enableCheatMode = false

[ingredients]
# Maximum search results to return in memory
maxSearchResults = 500
# Filter hidden ingredient items from sync
filterHidden = true

[performance]
# Async texture caching for item ingredient tooltips
asyncCaching = true
`);
  const [saved, setSaved] = useState(false);

  const handleSave = () => {
    setSaved(true);
    setTimeout(() => {
      setSaved(false);
      onOpenChange(false);
    }, 1200);
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-3xl border border-border bg-card p-0 rounded-none text-foreground shadow-2xl">
        <div className="border-b border-border p-4 bg-[color:var(--wt-bg3)] flex items-center justify-between">
          <div>
            <div className="flex items-center gap-2">
              <FileCode size={18} className="text-primary" />
              <DialogTitle className="font-heading text-base font-semibold">
                Config Editor · {configName}
              </DialogTitle>
            </div>
            <p className="mt-0.5 font-mono text-xs text-muted-foreground">
              Editing configuration for mod <strong>{modId}</strong>. A <code>.bak</code> snapshot is created automatically on save.
            </p>
          </div>

          <div className="flex items-center gap-1">
            <MetaButton
              type="button"
              onClick={() => setMode('form')}
              className={cn('text-xs', mode === 'form' && 'bg-accent text-accent-foreground font-semibold')}
            >
              <Edit3 size={12} className="mr-1 inline" />
              Form
            </MetaButton>
            <MetaButton
              type="button"
              onClick={() => setMode('raw')}
              className={cn('text-xs', mode === 'raw' && 'bg-accent text-accent-foreground font-semibold')}
            >
              <FileCode size={12} className="mr-1 inline" />
              Raw TOML
            </MetaButton>
            <MetaButton
              type="button"
              onClick={() => setMode('diff')}
              className={cn('text-xs', mode === 'diff' && 'bg-accent text-accent-foreground font-semibold')}
            >
              <Eye size={12} className="mr-1 inline" />
              Diff
            </MetaButton>
          </div>
        </div>

        <div className="p-5 max-h-[60vh] overflow-y-auto">
          {mode === 'form' && (
            <div className="space-y-4">
              <Plate className="p-4 space-y-3">
                <span className="wt-meta text-primary">[cheatMode]</span>
                <div>
                  <label className="flex items-center justify-between text-xs font-mono">
                    <span className="font-semibold text-foreground">enableCheatMode</span>
                    <input
                      type="checkbox"
                      defaultChecked={false}
                      className="rounded-none border-border"
                    />
                  </label>
                  <p className="font-mono text-[0.65rem] text-muted-foreground mt-0.5">
                    Set cheat mode enabled for all players with OP level 2.
                  </p>
                </div>
              </Plate>

              <Plate className="p-4 space-y-3">
                <span className="wt-meta text-primary">[ingredients]</span>
                <div className="space-y-2">
                  <div>
                    <label className="flex items-center justify-between text-xs font-mono">
                      <span className="font-semibold text-foreground">maxSearchResults</span>
                      <input
                        type="number"
                        defaultValue={500}
                        className="w-24 border border-border bg-card p-1 text-right font-mono text-xs focus:border-primary focus:outline-none"
                      />
                    </label>
                    <p className="font-mono text-[0.65rem] text-muted-foreground mt-0.5">
                      Maximum search results to return in memory.
                    </p>
                  </div>
                  <div>
                    <label className="flex items-center justify-between text-xs font-mono">
                      <span className="font-semibold text-foreground">filterHidden</span>
                      <input
                        type="checkbox"
                        defaultChecked={true}
                        className="rounded-none border-border"
                      />
                    </label>
                    <p className="font-mono text-[0.65rem] text-muted-foreground mt-0.5">
                      Filter hidden ingredient items from sync.
                    </p>
                  </div>
                </div>
              </Plate>

              <Plate className="p-4 space-y-3">
                <span className="wt-meta text-primary">[performance]</span>
                <div>
                  <label className="flex items-center justify-between text-xs font-mono">
                    <span className="font-semibold text-foreground">asyncCaching</span>
                    <input
                      type="checkbox"
                      defaultChecked={true}
                      className="rounded-none border-border"
                    />
                  </label>
                  <p className="font-mono text-[0.65rem] text-muted-foreground mt-0.5">
                    Async texture caching for item ingredient tooltips.
                  </p>
                </div>
              </Plate>
            </div>
          )}

          {mode === 'raw' && (
            <textarea
              value={rawToml}
              onChange={(e) => setRawToml(e.target.value)}
              rows={14}
              className="w-full border border-border bg-card p-3 font-mono text-xs text-foreground focus:border-primary focus:outline-none leading-relaxed"
            />
          )}

          {mode === 'diff' && (
            <div className="space-y-1 font-mono text-xs">
              <div className="border border-border p-2 bg-muted/20 text-muted-foreground">
                Comparing current edits against on-disk file:
              </div>
              <div className="bg-[color:var(--wt-ok)]/10 text-[color:var(--wt-ok)] border border-[color:var(--wt-ok)]/30 p-1.5">
                + asyncCaching = true
              </div>
              <div className="bg-[color:var(--wt-danger)]/10 text-[color:var(--wt-danger)] border border-[color:var(--wt-danger)]/30 p-1.5">
                - asyncCaching = false
              </div>
              <div className="text-muted-foreground p-1.5">
                &nbsp;&nbsp;maxSearchResults = 500
              </div>
            </div>
          )}
        </div>

        <div className="flex items-center justify-between border-t border-border p-4 bg-[color:var(--wt-bg3)]">
          <div className="flex items-center gap-2 text-xs font-mono text-muted-foreground">
            <RotateCcw size={13} />
            <span>Rollback available if changes cause boot errors</span>
          </div>

          <div className="flex items-center gap-2">
            <MetaButton type="button" onClick={() => onOpenChange(false)} className="text-xs">
              Cancel
            </MetaButton>
            <button
              type="button"
              onClick={handleSave}
              disabled={saved}
              className="bg-primary text-primary-foreground font-heading text-xs px-4 py-2 hover:bg-primary/90 transition-colors flex items-center gap-1.5"
            >
              {saved ? <CheckCircle2 size={13} /> : <Save size={13} />}
              {saved ? 'Saved & Backed Up!' : 'Save Changes'}
            </button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}
