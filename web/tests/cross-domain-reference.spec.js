import { test, expect } from '@playwright/test';
import contract from './fixtures/cross-domain-contract.json' with { type: 'json' };

async function serveCards(page, requests, languageStatus = () => 200, cards = contract) {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/domains':
        return route.fulfill({ json: cards.domains });
      case '/api/viewables':
        return route.fulfill({ json: cards.list });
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
      if (cards.details[address]) return route.fulfill({ json: cards.details[address] });
    }
    return route.fulfill({ status: 404, json: { error: 'not part of this contract' } });
  });

}

test('a saved country opens its language in the owning domain and the language links back', async ({ page }) => {
  const requests = [];
  await serveCards(page, requests);

  await page.goto('/');
  await page.getByRole('button', { name: 'United States', exact: true }).click();
  await page.getByRole('link', { name: 'English' }).click();
  await expect(page.getByText('en', { exact: true })).toBeVisible();
  expect(requests).toEqual(['Countries:Country/Q30', 'Languages:Language/Q1860']);

  await page.locator('.chip').getByRole('link', { name: 'United States' }).click();
  await expect(page.getByText('US', { exact: true }).filter({ visible: true })).toHaveCount(1);
  expect(requests).toEqual(['Countries:Country/Q30', 'Languages:Language/Q1860', 'Countries:Country/Q30']);
});

test('Show source fields applies across cards and survives a reload', async ({ page }) => {
  await serveCards(page, []);
  await page.goto('/');
  const show = page.getByRole('checkbox', { name: 'Show source fields' });
  const country = page.getByRole('button', { name: 'United States', exact: true });
  const sources = page.getByRole('link', { name: 'Wikidata: Q30', exact: true });
  await country.click();
  await expect(sources).toBeVisible();

  await show.uncheck();
  await expect(sources).toHaveCount(0);
  await page.getByRole('link', { name: 'English', exact: true }).click();
  await page.locator('.chip').getByRole('link', { name: 'United States' }).click();
  await expect(sources).toHaveCount(0);

  await page.reload();
  await country.click();
  await expect(show).not.toBeChecked();
  await expect(sources).toHaveCount(0);
  await show.check();
  await expect(sources).toBeVisible();
});

test('Hungary → Budapest → Hungary opens each target card and stops repeated inline objects', async ({ page }) => {
  const hungary = { type: 'Countries:Country', id: 'Q28', name: 'Hungary' };
  const budapest = { type: 'Countries:City', id: 'Q1781', name: 'Budapest' };
  const designation = { type: 'Countries:CapitalDesignation', id: 'capital-hungary', name: '' };
  const requests = [];
  await serveCards(page, requests, undefined, {
    domains: [{ name: 'Countries', types: [hungary.type, budapest.type] }],
    list: [hungary, budapest],
    details: {
      [`${hungary.type}/${hungary.id}`]: {
        ...hungary,
        fields: [
          { name: 'capital', kind: 'inline', nodes: [{ ...designation,
            fields: [{ name: 'city', kind: 'ref', ref: budapest }]
          }] },
          { name: 'notes', kind: 'text', value: 'Hungary is a country in Central Europe. '.repeat(450) },
          { name: 'repeatedObject', kind: 'inline', nodes: [{ ...hungary,
            fields: [{ name: 'isoCode', kind: 'text', value: 'HU' }]
          }] },
          { name: 'serverBackReference', kind: 'ref', ref: { name: 'Already shown', ancestorDepth: 0 } }
        ]
      },
      [`${budapest.type}/${budapest.id}`]: {
        ...budapest,
        fields: [{ name: 'capitalOfCountries', kind: 'inline', nodes: [{ ...designation,
          fields: [{ name: 'country', kind: 'ref', ref: hungary }]
        }] }]
      }
    }
  });

  await page.goto('/');
  const title = page.locator('main .card.heading:visible > .title .name');
  await page.getByRole('button', { name: 'Hungary', exact: true }).click();
  await expect(title).toHaveText('Hungary');
  const panel = page.locator('main.content');
  const root = panel.locator('.card.heading');
  const repeated = panel.getByRole('link', { name: 'Already shown', exact: true });
  await expect(repeated).toHaveCount(2);
  const anchor = '#' + await root.getAttribute('id');
  await expect(repeated.first()).toHaveAttribute('href', anchor);
  await expect(repeated.last()).toHaveAttribute('href', anchor);

  await repeated.last().scrollIntoViewIfNeeded();
  const scroll = () => panel.evaluate(element => element.scrollTop);
  const before = await scroll();
  expect(before).toBeGreaterThan(0);
  await repeated.last().click();
  await expect.poll(scroll).toBeLessThan(before);
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect.poll(scroll).toBe(before);

  await page.getByRole('link', { name: 'Budapest', exact: true }).click();
  await expect(title).toHaveText('Budapest');
  await page.getByRole('link', { name: 'Hungary', exact: true }).click();
  await expect(title).toHaveText('Hungary');
  await expect(repeated).toHaveCount(2);
  expect(requests).toEqual(['Countries:Country/Q28', 'Countries:City/Q1781', 'Countries:Country/Q28']);
  const back = page.getByRole('button', { name: '← Back', exact: true });
  await back.click();
  await expect(title).toHaveText('Budapest');
  await back.click();
  await expect(title).toHaveText('Hungary');
  expect(requests).toEqual(['Countries:Country/Q28', 'Countries:City/Q1781', 'Countries:Country/Q28']);
});

test('an absent target shows its caption as plain text and works again when the card returns', async ({ page }) => {
  let languageStatus = 503;
  await serveCards(page, [], () => languageStatus);
  await page.goto('/');
  const country = page.getByRole('button', { name: 'United States', exact: true });
  const english = page.getByRole('link', { name: 'English' });
  await country.click();
  await english.click();
  await expect(page.getByText('Could not load the card')).toBeVisible();
  await expect(english).toBeVisible();

  languageStatus = 404;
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

  const languages = page.locator('.field:has(> dt[title="languages"])');
  await languages.getByRole('button', { name: /languages \(/i }).click();
  const openedLanguage = page.waitForResponse(response =>
    decodeURIComponent(new URL(response.url()).pathname) === '/api/viewable/Languages:Language/Q5287');
  await languages.getByRole('link', { name: 'Japanese' }).click();
  expect((await openedLanguage).ok()).toBe(true);
  await expect(page.getByText('ja', { exact: true })).toBeVisible();

  const countries = page.locator('.field:has(> dt[title="languageOfCountries"])');
  await countries.getByRole('button', { name: /\(\d+\)/ }).click();
  const openedCountry = page.waitForResponse(response =>
    decodeURIComponent(new URL(response.url()).pathname) === '/api/viewable/Countries:Country/Q17');
  await countries.getByRole('link', { name: 'Japan' }).click();
  expect((await openedCountry).ok()).toBe(true);
  await expect(page.getByText('JP', { exact: true }).filter({ visible: true })).toHaveCount(1);
});

test('capital maps open both typed keys and show the shared details', async ({ page }) => {
  const germany = { type: 'Countries:Country', id: 'Q183', name: 'Germany' };
  const berlin = { type: 'Countries:Settlement', id: 'Q64', name: 'Berlin' };
  const details = {
    type: 'Countries:CapitalDetails', id: 'berlin-capital', name: '',
    fields: [{ name: 'appliesToPart', heading: 'Applies to part', kind: 'text', value: 'seat of government' }]
  };
  const requests = [];
  await serveCards(page, requests, undefined, {
    domains: [{ name: 'Countries', types: [germany.type, berlin.type] }],
    list: [germany, berlin],
    details: {
      [germany.type + '/' + germany.id]: {
        ...germany, fields: [{ name: 'capitals', heading: 'Capitals', kind: 'map', size: 1, open: false,
          entries: [{ key: berlin, details, detailsOpen: false }] }]
      },
      [berlin.type + '/' + berlin.id]: {
        ...berlin, fields: [{ name: 'capitalOfCountries', heading: 'Capital of countries', kind: 'map', size: 1, open: false,
          entries: [{ key: germany, details, detailsOpen: false }] }]
      }
    }
  });

  await page.goto('/');
  const title = page.locator('main .card.heading:visible > .title .name');
  await page.getByRole('button', { name: 'Germany', exact: true }).click();
  const qualifier = page.getByText('seat of government', { exact: true });
  const berlinLink = page.getByRole('link', { name: 'Berlin', exact: true });
  await expect(berlinLink).toBeHidden();
  await page.getByRole('button', { name: /capitals \(1\)/i }).click();
  await expect(berlinLink).toBeVisible();
  await expect(qualifier).toBeHidden();
  const berlinDetails = page.getByRole('button', { name: 'Details for Berlin' });
  await berlinDetails.click();
  await expect(qualifier).toBeVisible();
  await berlinDetails.click();
  await expect(qualifier).toBeHidden();
  await berlinLink.click();
  await expect(title).toHaveText('Berlin');
  await page.getByRole('button', { name: /capital of countries \(1\)/i }).click();
  await expect(qualifier).toBeHidden();
  await page.getByRole('button', { name: 'Details for Germany' }).click();
  await expect(qualifier).toBeVisible();
  await page.getByRole('link', { name: 'Germany', exact: true }).click();
  await expect(title).toHaveText('Germany');
  expect(requests).toEqual(['Countries:Country/Q183', 'Countries:Settlement/Q64', 'Countries:Country/Q183']);
});
