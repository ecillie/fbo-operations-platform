import { screen } from '@testing-library/react';
import type userEvent from '@testing-library/user-event';

type User = ReturnType<typeof userEvent.setup>;

export const picker = () => screen.findByRole('combobox', { name: /Parking spot/ });
export const option = (code: string) =>
  screen.getByRole('option', { name: new RegExp(`^${code},`) });

export async function choose(user: User, code: string) {
  await user.click(await picker());
  await user.click(option(code));
}
