import axe from 'axe-core';

export async function findAxeViolations(element: Element): Promise<axe.Result[]> {
  const { violations } = await axe.run(element, {
    // jsdom does no layout or painting, so axe cannot judge color contrast here.
    rules: { 'color-contrast': { enabled: false } },
  });
  return violations;
}
