import type { ReactElement } from 'react';
import { render, type RenderOptions } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { AppProviders } from '@/app/providers';

export function renderWithProviders(ui: ReactElement, options?: RenderOptions) {
  return render(<AppProviders>{ui}</AppProviders>, options);
}

export function renderRoute(
  path: string,
  element: ReactElement,
  initialEntry: string,
) {
  return renderWithProviders(
    <MemoryRouter
      initialEntries={[initialEntry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path={path} element={element} />
        <Route path="*" element={<div data-testid="route-outlet">other-route</div>} />
      </Routes>
    </MemoryRouter>,
  );
}
