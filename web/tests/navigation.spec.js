import { test, expect } from '@playwright/test';

// Each page once had its own way back: "← Explorer" on Quality, "← Browse" on Builder and a
// partial nav on Configure and Play, with different names for the same destinations. The
// domains also sat in the top bar beside those destinations as a row of class pickers.
const LINKS = ['Browse', 'Quality', 'Builder', 'Configure quiz', 'Play quizzes'];
const PAGES = [['/', 'Browse'], ['/quality', 'Quality'], ['/builder', 'Builder'],
  ['/configure', 'Configure quiz'], ['/play', 'Play quizzes']];

const domains = [
  { name: 'Countries', types: ['Countries:Country', 'Countries:Language'] },
  { name: 'Mythology', types: ['Mythology:Character'] },
  { name: 'Cats', types: ['Cats:Mammal'] }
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
      case '/api/quiz-setup': return route.fulfill({ json: { domains, formats: [] } });
      case '/api/fields': return route.fulfill({ json: [] });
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

test('Browse Back stays visible and returns through card selections and class changes', async ({ page }) => {
  const peak = 'Geography:Peak';
  const range = 'Geography:MountainRange';
  const scenery = { type: peak, id: 'Q1301834', name: 'Mount Scenery' };
  const barbeau = { type: peak, id: 'Q807788', name: 'Barbeau Peak' };
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const path = decodeURIComponent(url.pathname);
    if (path === '/api/domains') return route.fulfill({ json: [{ name: 'Geography', types: [peak, range] }] });
    if (path === '/api/groups') return route.fulfill({ json: null });
    if (path === '/api/viewables') return route.fulfill({ json: url.searchParams.get('type') === peak ? [scenery, barbeau] : [] });
    const item = [scenery, barbeau].find(value => path.endsWith('/' + value.id));
    return item ? route.fulfill({ json: { ...item, fields: [
      { name: 'Sources', kind: 'list', size: 2, open: false, values: ['First source', 'Second source'] }
    ] } }) : route.fulfill({ status: 404 });
  });

  await page.goto('/');
  const back = page.getByRole('button', { name: '← Back', exact: true });
  await expect(back).toBeVisible();
  await expect(back).toBeDisabled();
  const list = page.locator('.list');
  const title = page.locator('main .card.heading:visible .name');
  await list.getByRole('button', { name: scenery.name }).click();
  await page.getByRole('button', { name: 'Sources (2)' }).click();
  await list.getByRole('button', { name: barbeau.name }).click();
  await expect(title).toHaveText(barbeau.name);
  await page.getByLabel('Class').selectOption(range);
  await expect(title).toHaveCount(0);
  await back.click();
  await expect(title).toHaveText(barbeau.name);
  await back.click();
  await expect(title).toHaveText(scenery.name);
  await expect(page.getByText('Second source')).toBeVisible();
  await back.click();
  await expect(title).toHaveCount(0);
  await expect(back).toBeDisabled();
});

test('a card moves to a window and back with its fields and source visibility', async ({ page }) => {
  const country = 'Countries:Country';
  const countries = [
    { type: country, id: 'Q28', name: 'Hungary' },
    { type: country, id: 'Q183', name: 'Germany' }
  ];
  const statement = 'Hungary → shares border with → Austria';
  const routeHelp = 'The “Land neighbours” route found Austria for landNeighbours. Supporting Wikidata properties: shares border with (P47). This field links to the “All countries” population. The final field contains this entity.';
  await page.route('**/api/**', async (route) => {
    const path = decodeURIComponent(new URL(route.request().url()).pathname);
    if (path === '/api/domains') {
      return route.fulfill({ json: [{ name: 'Countries', types: [country] }] });
    }
    if (path === '/api/groups') return route.fulfill({ json: null });
    if (path === '/api/viewables') return route.fulfill({ json: countries });
    const item = countries.find(value => path.endsWith('/' + value.id));
    if (item) return route.fulfill({ json: { ...item, fields: [
      { name: 'Regions', kind: 'list', size: 2, open: false, values: ['Pest', 'Nógrád'] },
      { name: '@instance-sources', heading: 'Sources', kind: 'ref', sourceField: true, ref: {
        name: 'Wikidata', url: 'https://www.wikidata.org/wiki/Q28', inline: {
          fields: [
            { name: 'wikidataStatements', heading: 'Wikidata statements', kind: 'linked-text',
              links: [{ text: statement, url: 'https://www.wikidata.org/wiki/Q28#P47' }] },
            { name: 'wikidataRelationRouteMatches', heading: 'Wikidata relation route matches', kind: 'text',
              value: 'Land neighbours → Austria', hoverText: routeHelp }
          ]
        }
      } }
    ] } });
    return route.fulfill({ status: 404 });
  });

  await page.goto('/');
  await page.getByRole('button', { name: 'Hungary', exact: true }).click();
  await page.getByRole('button', { name: 'Regions (2)' }).click();
  await page.getByRole('button', { name: 'To window' }).click();
  const detached = page.getByRole('dialog', { name: 'Hungary' });
  await expect(detached.getByText('Nógrád')).toBeVisible();
  await expect(detached.getByText('Wikidata')).toBeVisible();
  await detached.getByRole('button', { name: 'expand', exact: true }).click();
  await expect(detached.getByRole('link', { name: statement })).toHaveAttribute('href',
    'https://www.wikidata.org/wiki/Q28#P47');
  await expect(detached.getByText('Land neighbours → Austria')).toHaveAttribute('title', routeHelp);
  await expect(page.getByRole('button', { name: 'Show window' })).toBeVisible();
  await page.getByRole('checkbox', { name: 'Show source fields' }).uncheck();
  await expect(detached.getByText('Wikidata')).toHaveCount(0);
  await expect(detached.getByText('Land neighbours → Austria')).toHaveCount(0);
  await expect(detached.getByRole('link', { name: statement })).toHaveCount(0);

  await page.getByRole('button', { name: 'Germany', exact: true }).click();
  await expect(detached.getByText('Nógrád')).toBeVisible();
  await detached.getByRole('button', { name: 'Close window' }).click();
  await expect(detached).toHaveCount(0);
  await expect(page.locator('.card.heading').getByText('Nógrád')).toBeVisible();
  await expect(page.locator('.card.heading').getByText('Wikidata')).toHaveCount(0);

  await page.getByRole('checkbox', { name: 'Show source fields' }).check();
  await expect(page.locator('.card.heading').getByText('Wikidata')).toBeVisible();
});

for (const path of ['/', '/quality', '/configure']) {
  test(`${path} lists domains alphabetically and keeps the default selection`, async ({ page }) => {
    await serve(page, []);
    await page.goto(path);
    const domain = page.getByRole('combobox', { name: 'Domain', exact: true });
    await expect(domain.locator('option')).toHaveText(['Cats', 'Countries', 'Mythology']);
    await expect(domain).toHaveValue('Countries');
  });
}

test('Browse selects nested groups, lists their members, and restores the group on Back', async ({ page }) => {
  const country = 'Countries:Country';
  const city = 'Countries:City';
  const hungary = { type: country, id: 'Q28', name: 'Hungary' };
  const serbia = { type: country, id: 'Q403', name: 'Serbia' };
  const budapest = { type: city, id: 'Q1781', name: 'Budapest' };
  const unMembers = 'By political status/UN members';
  const groups = {
    name: 'All Country', fullName: 'all', count: 2, children: [
      { name: 'By political status', fullName: 'By political status', count: 2, children: [
        { name: 'UN members', fullName: unMembers, count: 1 },
        { name: 'Unassigned', fullName: 'By political status/Unassigned', count: 0 }
      ] },
      { name: 'Continent', fullName: 'Countries/Continent', role: 'FACET', count: 2, children: [
        { name: 'Europe', fullName: 'Countries/Continent/Europe', role: 'BUCKET', count: 2 }
      ] }
    ]
  };
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const type = url.searchParams.get('type');
    switch (decodeURIComponent(url.pathname)) {
      case '/api/domains':
        return route.fulfill({ json: [{ name: 'Countries', types: [country, city] }] });
      case '/api/groups':
        return route.fulfill({ json: type === country ? groups : null });
      case '/api/viewables': {
        const scope = url.searchParams.get('group');
        const members = type === city ? [budapest] : {
          [unMembers]: [hungary],
          'By political status/Unassigned': []
        }[scope] ?? [hungary, serbia];
        return route.fulfill({ json: members });
      }
      case '/api/viewable/Countries:Country/Q28':
        return route.fulfill({ json: { ...hungary, fields: [{ name: 'capital', kind: 'ref', ref: budapest }] } });
      case '/api/viewable/Countries:City/Q1781':
        return route.fulfill({ json: { ...budapest, fields: [] } });
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/');
  const group = page.getByRole('combobox', { name: 'Group', exact: true });
  const countryType = page.getByRole('combobox', { name: 'Class', exact: true });
  const card = page.locator('main .card.heading:visible > .title .name');
  const hungaryRow = page.getByRole('button', { name: 'Hungary', exact: true });
  const serbiaRow = page.getByRole('button', { name: 'Serbia', exact: true });
  await expect(group.locator('option')).toHaveText([
    'All instances', 'By political status (2)', 'By political status › UN members (1)',
    'By political status › Unassigned (0)', 'Continent › Europe (2)'
  ]);
  await expect(serbiaRow).toBeVisible();

  await group.selectOption('By political status');
  const children = page.getByRole('region', { name: 'Child groups' });
  await children.getByRole('button', { name: 'UN members (1)' }).click();
  await expect(group).toHaveValue(unMembers);
  await expect(page.getByRole('heading', { name: 'Members (1)' })).toBeVisible();
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(group).toHaveValue('By political status');
  await expect(children).toBeVisible();

  await group.selectOption(unMembers);
  await expect(serbiaRow).toHaveCount(0);
  await hungaryRow.click();
  await page.getByRole('link', { name: 'Budapest', exact: true }).click();
  await expect(card).toHaveText('Budapest');
  await expect(group).toBeDisabled();
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(card).toHaveText('Hungary');
  await expect(group).toHaveValue(unMembers);
  await expect(serbiaRow).toHaveCount(0);

  await group.selectOption('By political status/Unassigned');
  await expect(page.getByText('No instances in this group.')).toBeVisible();
  await group.selectOption('');
  await expect(serbiaRow).toBeVisible();

  await countryType.selectOption(city);
  await expect(group).toBeDisabled();
  await expect(group).toHaveValue('');
});

test('Afghanistan opens Pamir and Wakhi, and Back restores both scroll positions', async ({ page }) => {
  await page.setViewportSize({ width: 1100, height: 390 });
  const countryType = 'Countries:Country';
  const languageType = 'Languages:Language';
  const afghanistan = { type: countryType, id: 'Q889', name: 'Afghanistan' };
  const pamir = { type: languageType, id: 'Q1772864', name: 'Pamir' };
  const wakhi = { type: languageType, id: 'Q34208', name: 'Wakhi' };
  const members = [wakhi, ...['Yazgulyam', 'Sanglechi', 'Munji', 'Yadgha', 'Old Wanji',
    'Ishkashimi', 'Shughni', 'Sarikoli'].map(name => ({ type: languageType, id: name, name }))];
  const requests = [];
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const type = url.searchParams.get('type');
    const path = decodeURIComponent(url.pathname);
    switch (path) {
      case '/api/domains':
        return route.fulfill({ json: [
          { name: 'Countries', types: [countryType] }, { name: 'Languages', types: [languageType] }
        ] });
      case '/api/groups':
        return route.fulfill({ json: type === countryType ? null
          : { children: [{ name: 'Pamir', fullName: 'Pamir', count: members.length }] } });
      case '/api/viewables':
        return route.fulfill({ json: type === countryType ? [afghanistan] : members });
      case `/api/viewable/${countryType}/Q889`:
        requests.push(path);
        return route.fulfill({ json: { ...afghanistan, fields: [
          { name: 'overview', kind: 'text', value: 'Afghanistan is in Asia. '.repeat(450) },
          { name: 'languages', kind: 'map', size: 1, open: false, entries: [{ key: pamir }] },
          { name: 'notes', kind: 'text', value: 'More about Afghanistan. '.repeat(250) }
        ] } });
      case `/api/viewable/${languageType}/Q1772864`:
        requests.push(path);
        return route.fulfill({ json: { type: languageType, group: 'Pamir' } });
      case `/api/viewable/${languageType}/Q34208`:
        requests.push(path);
        return route.fulfill({ json: { ...wakhi, fields: [{ name: 'languageCode', kind: 'text', value: 'wbl' }] } });
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/');
  await page.getByRole('button', { name: 'Afghanistan', exact: true }).click();
  await page.getByRole('button', { name: 'languages (1)' }).click();
  const panel = page.locator('main.content');
  const scroll = () => panel.evaluate(element => element.scrollTop);
  const pamirLink = panel.getByRole('link', { name: 'Pamir', exact: true });
  await pamirLink.scrollIntoViewIfNeeded();
  const linkColor = await pamirLink.evaluate(link => getComputedStyle(link).color);
  const countryScroll = await scroll();
  expect(countryScroll).toBeGreaterThan(0);
  await pamirLink.click();

  const group = page.getByRole('combobox', { name: 'Group', exact: true });
  const membersRegion = panel.getByRole('region', { name: 'Members (9)' });
  await expect(group).toHaveValue('Pamir');
  await expect(panel.getByRole('heading', { name: 'Pamir', exact: true })).toBeVisible();
  const wakhiRow = membersRegion.getByRole('button', { name: 'Wakhi', exact: true });
  await expect(wakhiRow).toHaveCSS('color', linkColor);
  await wakhiRow.scrollIntoViewIfNeeded();
  await panel.evaluate(element => { element.scrollTop = 55; });
  const groupScroll = await scroll();
  expect(groupScroll).toBeGreaterThan(0);
  await wakhiRow.click();
  await expect(panel.getByText('wbl', { exact: true })).toBeVisible();

  const back = page.getByRole('button', { name: '← Back', exact: true });
  await back.click();
  await expect(membersRegion).toBeVisible();
  await expect(group).toHaveValue('Pamir');
  await expect.poll(scroll).toBe(groupScroll);
  await back.click();
  await expect(group).toHaveValue('');
  await expect(pamirLink).toBeVisible();
  await expect.poll(scroll).toBe(countryScroll);
  expect(requests).toEqual([
    `/api/viewable/${countryType}/Q889`,
    `/api/viewable/${languageType}/Q1772864`,
    `/api/viewable/${languageType}/Q34208`
  ]);
});
