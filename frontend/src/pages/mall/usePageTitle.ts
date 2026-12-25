import { useEffect } from 'react';

/**
 * Lightweight SPA SEO helper: updates document title and meta description.
 * No SSR/Open Graph generation is implied.
 */
export function usePageTitle(title: string, description?: string): void {
  useEffect(() => {
    const previousTitle = document.title;
    document.title = title;

    let meta: HTMLMetaElement | null = null;
    let previousDescription: string | null = null;
    if (description) {
      meta = document.querySelector<HTMLMetaElement>('meta[name="description"]');
      if (!meta) {
        meta = document.createElement('meta');
        meta.name = 'description';
        document.head.appendChild(meta);
      } else {
        previousDescription = meta.content;
      }
      meta.content = description;
    }

    return () => {
      document.title = previousTitle;
      if (meta) {
        if (previousDescription === null && meta.parentNode) {
          meta.parentNode.removeChild(meta);
        } else if (previousDescription !== null) {
          meta.content = previousDescription;
        }
      }
    };
  }, [description, title]);
}
