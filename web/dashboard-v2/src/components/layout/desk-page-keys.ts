import { Children, Fragment, isValidElement, type ReactNode } from 'react';

export function deskPageWrapperKey(child: ReactNode, index: number): string {
  return isValidElement(child) && child.key != null ? String(child.key) : String(index);
}

/** Fragments collapse into one DeskPage slot — unwrap so section headers keep page gap. */
export function flattenDeskStations(children: ReactNode): ReactNode[] {
  const out: ReactNode[] = [];
  Children.forEach(children, (child) => {
    if (child == null || child === false || child === true) return;
    if (isValidElement(child) && child.type === Fragment) {
      out.push(
        ...flattenDeskStations((child.props as { children?: ReactNode }).children),
      );
      return;
    }
    out.push(child);
  });
  return out;
}

