import type { Type } from '@angular/core';
import { loaders } from '../.angular/modules';

// Catalogue généré à partir de modules.conf avant « pnpm run build » et « pnpm start ».
export { injectChat, injectGym, injectNotes, injectPhotos, injectStocks } from '../.angular/modules';

type Screen = keyof typeof loaders;
export type ScreenLoader = () => Promise<Type<unknown>>;

const MODULES: Readonly<Record<Screen, ScreenLoader | null>> = loaders;

/** undefined : écran du socle ; null : écran non construit. */
export function screenLoader(key: string): ScreenLoader | null | undefined {
  return Object.hasOwn(MODULES, key) ? MODULES[key as Screen] : undefined;
}
