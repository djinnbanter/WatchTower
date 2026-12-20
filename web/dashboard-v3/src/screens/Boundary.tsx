import { Component, type ErrorInfo, type ReactNode } from 'react';
import { PageCrashed, RootCrashed, StaleChunk } from './States';
import { isStaleChunk } from './states-copy';

type PageProps = { page: string; resetKey: string; children: ReactNode };
type State = { error?: Error };

function asError(e: unknown): Error {
  return e instanceof Error ? e : new Error(String(e));
}

export class PageBoundary extends Component<PageProps, State> {
  state: State = {};

  static getDerivedStateFromError(error: unknown): State {
    return { error: asError(error) };
  }

  componentDidCatch(error: unknown, info: ErrorInfo): void {
    console.error(error, info.componentStack);
  }

  componentDidUpdate(prev: PageProps): void {
    if (this.state.error && prev.resetKey !== this.props.resetKey) this.setState({ error: undefined });
  }

  render() {
    const { error } = this.state;
    if (!error) return this.props.children;
    return isStaleChunk(error) ? <StaleChunk /> : <PageCrashed page={this.props.page} error={error} />;
  }
}

export class RootBoundary extends Component<{ children: ReactNode }, State> {
  state: State = {};

  static getDerivedStateFromError(error: unknown): State {
    return { error: asError(error) };
  }

  componentDidCatch(error: unknown, info: ErrorInfo): void {
    console.error(error, info.componentStack);
  }

  render() {
    return this.state.error ? <RootCrashed /> : this.props.children;
  }
}
