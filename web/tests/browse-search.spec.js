import { expect, test } from '@playwright/test';

const type = 'Painting:Painter';
const pieter = { type, id: 'Q43270', name: 'Pieter Bruegel the Elder' };
const jan = { type, id: 'Q209050', name: 'Jan Brueghel the Elder' };
const other = { type, id: 'Q762', name: 'Leonardo da Vinci' };
const group = { name: 'Family', fullName: 'Family', count: 2 };

async function servePainters(page) {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const path = decodeURIComponent(url.pathname);
    switch (path) {
      case '/api/domains': return route.fulfill({ json: [{ name: 'Painting', types: [type] }] });
      case '/api/groups': return route.fulfill({ json: { children: [group] } });
      case '/api/viewables': return route.fulfill({ json: url.searchParams.has('group') ? [pieter, jan] : [pieter, jan, other] });
      case `/api/viewable/${type}/${pieter.id}`: return route.fulfill({ json: { ...pieter, fields: [] } });
      case `/api/viewable/${type}/${jan.id}`: return route.fulfill({ json: { ...jan, fields: [] } });
      default: return route.fulfill({ status: 404 });
    }
  });
}

test('Browse counts, highlights, and steps through case-insensitive name hits', async ({ page }) => {
  await servePainters(page);
  await page.goto('/');
  const search = page.getByRole('searchbox', { name: 'Search instance names' });
  const count = page.getByRole('status');
  const list = page.locator('.list');
  const card = page.locator('main .card.heading:visible .name');
  const next = page.getByRole('button', { name: 'Next hit' });
  const previous = page.getByRole('button', { name: 'Previous hit' });
  await expect(list.getByRole('button')).toHaveCount(3);

  await search.fill('BRUEG');
  await expect(count).toHaveText('2 hits');
  await expect(list.locator('mark')).toHaveText(['Brueg', 'Brueg']);
  await expect(list.getByRole('button', { name: other.name })).toHaveCount(0);
  await expect(card).toHaveCount(0);

  await search.press('Enter');
  await expect(count).toHaveText('1 of 2 hits');
  await expect(card).toHaveText(pieter.name);
  await expect(card.locator('mark')).toHaveText('Brueg');
  await expect(list.locator('[aria-current=true]')).toHaveText(pieter.name);
  await next.click();
  await expect(count).toHaveText('2 of 2 hits');
  await expect(card).toHaveText(jan.name);
  await next.click();
  await expect(count).toHaveText('1 of 2 hits');
  await previous.click();
  await expect(count).toHaveText('2 of 2 hits');
  await search.press('Shift+Enter');
  await expect(count).toHaveText('1 of 2 hits');
  await expect(page.getByRole('button', { name: '← Back', exact: true })).toBeEnabled();

  await search.fill('.');
  await expect(count).toHaveText('0 hits');
  await expect(next).toBeDisabled();
  await expect(previous).toBeDisabled();
  await expect(page.locator('mark')).toHaveCount(0);
  await search.fill('');
  await expect(count).toHaveCount(0);
  await expect(list.getByRole('button')).toHaveCount(3);
});

test('on a phone, hit navigation stays visible on cards and Back returns to the group', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 730 });
  await servePainters(page);
  await page.goto('/');
  await page.getByRole('combobox', { name: 'Group' }).selectOption(group.fullName);
  const search = page.getByRole('searchbox', { name: 'Search instance names' });
  const count = page.getByRole('status');
  const next = page.getByRole('button', { name: 'Next hit' });
  await search.fill('the');
  await expect(count).toHaveText('2 hits');
  await expect(page.getByRole('region', { name: 'Members (2)' }).locator('mark')).toHaveText(['the', 'the']);
  await next.click();
  await expect(count).toHaveText('1 of 2 hits');
  await expect(next).toBeVisible();
  await next.click();
  await expect(count).toHaveText('2 of 2 hits');
  await expect(page.locator('main .card.heading:visible .name')).toHaveText(jan.name);
  const back = page.getByRole('button', { name: '← Back', exact: true });
  await back.click();
  await expect(page.locator('main .card.heading:visible .name')).toHaveText(pieter.name);
  await back.click();
  await expect(page.getByRole('heading', { name: group.name })).toBeVisible();
  await expect(search).toHaveValue('the');
  await expect(count).toHaveText('2 hits');
  await back.click();
  await expect(page.getByRole('combobox', { name: 'Group' })).toHaveValue('');
});
