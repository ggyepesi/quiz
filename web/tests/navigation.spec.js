import { test, expect } from '@playwright/test';

// Each page once had its own way back: "← Explorer" on Quality, "← Browse" on Builder and a
// partial nav on Configure and Play, with different names for the same destinations. The
// domains also sat in the top bar beside those destinations as a row of class pickers.
const LINKS = ['Browse', 'Quality', 'Builder', 'Configure quiz', 'Play quizzes'];
const PAGES = [['/', 'Browse'], ['/quality', 'Quality'], ['/builder', 'Builder'],
  ['/configure', 'Configure quiz'], ['/play', 'Play quizzes']];

const domains = [
  { name: 'Countries', types: ['Countries:Country', 'Countries:Language'] },
  { name: 'Mythology', types: ['Mythology:Character'] }
];

async function serve(page, lists) {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/domains': return route.fulfill({ json: domains });
      case '/api/viewables':
        lists.push(url.searchParams.get('type'));
        return route.fulfill({ json: [] });
      case '/api/dimensions': case '/api/coverage': return route.fulfill({ json: [] });
      case '/api/groups': return route.fulfill({ json: null });
      case '/api/quiz-setup': return route.fulfill({ json: { domains: [], formats: [] } });
      case '/api/saved-quizzes': return route.fulfill({ json: [] });
    }
    return route.fulfill({ status: 404, json: { error: 'not part of this test' } });
  });
}

for (const [path, current] of PAGES) {
  test(`${path} shows the one site navigation with ${current} as the current page`, async ({ page }) => {
    await serve(page, []);
    await page.goto(path);
    const nav = page.getByRole('navigation', { name: 'Site' });
    await expect(nav.getByRole('link')).toHaveText(LINKS);
    await expect(nav.locator('[aria-current="page"]')).toHaveText(current);
    await expect(page.getByText('Explorer')).toHaveCount(0);
  });
}

test('Browse chooses a domain and then one of its classes from two dropdowns', async ({ page }) => {
  const lists = [];
  await serve(page, lists);
  await page.goto('/');
  const domain = page.getByLabel('Domain');
  const type = page.getByLabel('Class');
  await expect(domain).toHaveValue('Countries');
  await expect(type).toHaveValue('Countries:Country');
  await expect(page.getByRole('navigation', { name: 'Site' }).getByRole('combobox')).toHaveCount(0);

  await type.selectOption('Countries:Language');
  await expect.poll(() => lists.at(-1)).toBe('Countries:Language');

  await domain.selectOption('Mythology');
  await expect(type).toHaveValue('Mythology:Character');
  await expect(type.locator('option')).toHaveText(['Character']);
  await expect.poll(() => lists.at(-1)).toBe('Mythology:Character');
});
