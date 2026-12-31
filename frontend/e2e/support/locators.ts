// The locators the specs share. Names match exactly, so a check cannot pass on a similar element.
import type { Locator, Page } from '@playwright/test';

/** The page's main heading. */
export const heading = (page: Page, name: string) =>
  page.getByRole('heading', { name, level: 1, exact: true });
export const button = (scope: Page | Locator, name: string) =>
  scope.getByRole('button', { name, exact: true });
export const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true });
export const field = (scope: Page | Locator, name: string) =>
  scope.getByRole('textbox', { name, exact: true });
export const dialog = (page: Page, name: string) => page.getByRole('dialog', { name, exact: true });
/** A value of a visit's or a spot's data list. */
export const value = (page: Page, text: string) =>
  page.getByRole('definition').filter({ hasText: new RegExp(`^${text}$`) });
