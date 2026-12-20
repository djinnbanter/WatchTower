import type { ComponentType } from 'react';

export function placeholderFor(label: string): ComponentType {
  return function Placeholder() {
    return (
      <section>
        <h1 className="t-title">{label}</h1>
        <p>This view is not ready in this version.</p>
      </section>
    );
  };
}
