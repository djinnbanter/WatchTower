import { useEffect, useState, type ReactNode } from 'react';
import { SidebarInset, SidebarProvider } from '@/components/ui/sidebar';
import { TooltipProvider } from '@/components/ui/tooltip';
import { AppSidebar } from './AppSidebar';
import { SiteHeader } from './SiteHeader';
import { SupportBuilderModal } from '../modals/SupportBuilderModal';
import { useNav } from '@/nav';

/** App chrome: collapsible sidebar + header. Pages render inside as children. */
export function DeskShell({ children }: { children: ReactNode }) {
  const { page } = useNav();
  const [supportOpen, setSupportOpen] = useState(false);

  useEffect(() => {
    const onOpenSupport = () => setSupportOpen(true);
    window.addEventListener('wt:open-support', onOpenSupport);
    return () => window.removeEventListener('wt:open-support', onOpenSupport);
  }, []);

  return (
    <TooltipProvider>
      <a
        href="#main"
        className="sr-only focus:not-sr-only focus:absolute focus:z-50 focus:m-2 focus:border focus:border-ring focus:bg-background focus:px-3 focus:py-2 focus:text-sm"
      >
        Skip to content
      </a>
      <SidebarProvider className="h-dvh min-h-0 overflow-hidden bg-transparent">
        <AppSidebar />
        <SidebarInset className="min-h-0 min-w-0 overflow-hidden bg-transparent shadow-none">
          <SiteHeader />
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            <div key={page} className="flex min-h-0 flex-1 flex-col overflow-hidden wt-page-transition">
              {children}
            </div>
          </div>
        </SidebarInset>
      </SidebarProvider>

      <SupportBuilderModal open={supportOpen} onOpenChange={setSupportOpen} />
    </TooltipProvider>
  );
}

