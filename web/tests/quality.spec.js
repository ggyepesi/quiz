import { test, expect } from '@playwright/test';

// The Field and Coverage cells were both styled display:flex. Neighbouring non-cells are
// wrapped into one anonymous table cell, so the two shared a column and every later value
// sat one column left of its heading.
test('every Quality value sits under its own column heading', async ({ page }) => {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/domains') {
      return route.fulfill({ json: [{ name: 'Movies', types: ['Movies:Movie'] }] });
    }
    if (url.pathname === '/api/coverage') {
      return route.fulfill({ json: [{ label: 'Also known as', path: 'alternateNames', present: 8975,
        total: 20000, expectation: 'NONE', verdict: 'OK' }] });
    }
    return route.fulfill({ status: 404, json: {} });
  });
  await page.goto('/quality');

  const headings = page.locator('thead th');
  const cells = page.locator('tbody tr').first().locator('td');
  await expect(headings).toHaveCount(6);
  await expect(cells).toHaveCount(6);
  for (let i = 0; i < await headings.count(); i++) {
    const heading = await headings.nth(i).boundingBox();
    const cell = await cells.nth(i).boundingBox();
    expect(Math.abs(cell.x - heading.x), `column ${i}`).toBeLessThan(1);
    expect(Math.abs(cell.width - heading.width), `column ${i}`).toBeLessThan(1);
  }
  await expect(cells.nth(2)).toHaveText('8,975');
  await expect(cells.nth(3)).toHaveText('11,025');
});
