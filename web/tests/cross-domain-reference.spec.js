import { test, expect } from '@playwright/test';
import contract from './fixtures/cross-domain-contract.json' with { type: 'json' };

async function serveCards(page, requests, languageStatus = () => 200) {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/domains':
        return route.fulfill({ json: contract.domains });
      case '/api/viewables':
        return route.fulfill({ json: contract.list });
      case '/api/dimensions':
        return route.fulfill({ json: [] });
      case '/api/groups':
        return route.fulfill({ json: null });
    }
    const prefix = '/api/viewable/';
    if (url.pathname.startsWith(prefix)) {
      const address = decodeURIComponent(url.pathname.slice(prefix.length));
      requests.push(address);
      if (address === 'Languages:Language/Q1860') {
        const status = languageStatus();
        if (status !== 200) return route.fulfill({ status, json: {} });
      }
      if (contract.details[address]) return route.fulfill({ json: contract.details[address] });
    }
    return route.fulfill({ status: 404, json: { error: 'not part of this contract' } });
  });

}

test('a saved country opens its language in the owning domain and the language links back', async ({ page }) => {
  const requests = [];
  await serveCards(page, requests);

  await page.goto('/');
  await page.getByRole('button', { name: 'United States', exact: true }).click();
  await page.getByRole('button', { name: 'English' }).click();
  await expect(page.getByText('en', { exact: true })).toBeVisible();
  expect(requests).toEqual(['Countries:Country/Q30', 'Languages:Language/Q1860']);

  await page.locator('.chip').getByRole('button', { name: 'United States' }).click();
  await expect(page.getByText('US', { exact: true })).toHaveCount(2);
  expect(requests).toEqual(['Countries:Country/Q30', 'Languages:Language/Q1860', 'Countries:Country/Q30']);
});

test('an absent target shows its caption as plain text and works again when the card returns', async ({ page }) => {
  let languageStatus = 503;
  await serveCards(page, [], () => languageStatus);
  await page.goto('/');
  const country = page.getByRole('button', { name: 'United States', exact: true });
  const english = page.getByRole('button', { name: 'English' });
  await country.click();
  await english.click();
  await expect(page.getByText('Could not load the card')).toBeVisible();
  await expect(english).toBeVisible();

  languageStatus = 404;
  await english.click();
  await english.click();
  await expect(page.getByText('English (not available)', { exact: true })).toBeVisible();
  await expect(english).toHaveCount(0);
  await expect(page.getByRole('link', { name: 'English' })).toHaveCount(0);

  languageStatus = 200;
  await country.click();
  await english.click();
  await expect(page.getByText('en', { exact: true })).toBeVisible();
});

test('Japan and Japanese open each other from the saved projects', async ({ page }) => {
  test.skip(process.env.QUIZ_SAVED_PROJECTS !== 'true', 'Requires the saved Countries and Languages projects on the Java server');

  await page.goto('/');
  await page.getByLabel('Domain').selectOption('Countries');
  await page.getByLabel('Class').selectOption('Countries:Country');
  await page.getByPlaceholder('Search…').fill('Japan');
  await page.getByRole('button', { name: 'Japan', exact: true }).click();

  const openedLanguage = page.waitForResponse(response =>
    decodeURIComponent(new URL(response.url()).pathname) === '/api/viewable/Languages:Language/Q5287');
  await page.locator('.field:has(> dt[title="officialLanguage"])')
    .getByRole('button', { name: 'Japanese' }).click();
  expect((await openedLanguage).ok()).toBe(true);
  await expect(page.getByText('ja', { exact: true })).toBeVisible();

  const openedCountry = page.waitForResponse(response =>
    decodeURIComponent(new URL(response.url()).pathname) === '/api/viewable/Countries:Country/Q17');
  await page.locator('.field:has(> dt[title="countries"])')
    .getByRole('button', { name: 'Japan' }).click();
  expect((await openedCountry).ok()).toBe(true);
  await expect(page.getByText('JP', { exact: true })).toHaveCount(2);
});
