import { test, expect } from '@playwright/test';
import contract from './fixtures/egyptian-symbol-contract.json' with { type: 'json' };

async function serveCards(page, details = contract.details) {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/domains') {
      await route.fulfill({ json: contract.domains });
    } else if (url.pathname === '/api/viewables') {
      await route.fulfill({ json: contract.list });
    } else if (url.pathname === '/api/dimensions') {
      await route.fulfill({ json: [] });
    } else if (url.pathname === '/api/groups') {
      await route.fulfill({ json: null });
    } else if (url.pathname.startsWith('/api/viewable/')) {
      const id = decodeURIComponent(url.pathname.split('/').at(-1));
      await route.fulfill({ json: details[id] });
    } else {
      await route.fulfill({ status: 404, json: { error: 'not part of this contract' } });
    }
  });
}

test('the generic card renders a Wikipedia-acquired Egyptian deity symbol', async ({ page }) => {
  await serveCards(page);
  await page.goto('/');
  await page.getByRole('button', { name: 'Amun' }).click();

  await expect(page.getByText('was sceptre')).toBeVisible();
  await page.getByRole('button', { name: /Sources \(2\)/ }).click();
  await expect(page.getByRole('link', { name: 'Wikipedia: Amun' }))
    .toHaveAttribute('href', 'https://en.wikipedia.org/wiki/Amun');

  await page.getByRole('button', { name: 'Anubis' }).click();
  await expect(page.locator('.title .name')).toHaveText('Anubis');
  await expect(page.getByText('was sceptre')).toHaveCount(0);
});

test('a configured image reports a failed download, and an absent image stays absent', async ({ page }) => {
  const details = structuredClone(contract.details);
  const amun = Object.values(details).find(card => card.name === 'Amun');
  const flagUrl = '/api/image/Egyptian%20Gods:EgyptianDeity/Q10121/exampleImage';
  amun.fields.push({ name: 'exampleImage', kind: 'image', url: flagUrl });
  await serveCards(page, details);
  await page.route('**/api/image/**', route => route.fulfill({ status: 502 }));

  await page.goto('/');
  await page.getByRole('button', { name: 'Amun', exact: true }).click();
  const failed = page.getByRole('status').getByText('Couldn’t load image', { exact: true });
  await expect(failed).toBeVisible();
  await expect(page.getByRole('button', { name: 'Zoom image' })).toHaveCount(0);

  await page.getByRole('button', { name: 'Anubis', exact: true }).click();
  await expect(page.locator('.title .name')).toHaveText('Anubis');
  await expect(failed).toHaveCount(0);
  await expect(page.locator('dt[title="exampleImage"]')).toHaveCount(0);
});
