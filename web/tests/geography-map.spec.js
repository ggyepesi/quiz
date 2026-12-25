import { test, expect } from '@playwright/test';

const mapFields = [{ name: 'openMap', kind: 'map-action' }];

const danube = { type: 'Geography:River', id: 'Q1653', name: 'Danube', fields: mapFields };
const nile = { type: 'Geography:River', id: 'Q3392', name: 'Nile', fields: mapFields };
const aare = { type: 'Geography:River', id: 'Q1675', name: 'Aare', fields: mapFields };
const colorado = { type: 'Geography:River', id: 'Q1265', name: 'Colorado River' };
const orion = { type: 'Constellations:Constellation', id: 'Q8860', name: 'Orion', fields: mapFields };
const orionBoundary = { type: 'IAU whole-sky map:ConstellationBoundary', id: 'ORI', name: 'ORI' };
const skySource = 'https://cdsarc.cds.unistra.fr/viz-bin/cat/VI/49';
const danubeSource = 'https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/ne_10m_rivers_lake_centerlines_scale_rank.geojson';
const aareSource = 'https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/ne_10m_rivers_europe.geojson';
const globalRivers = { resource: 'ne_10m_rivers_lake_centerlines_scale_rank.geojson', priority: 1,
  name: 'Global rivers and lake centerlines', sourceUrl: danubeSource };
const regionalRivers = { resource: 'ne_10m_rivers_europe.geojson', priority: 2,
  name: 'Regional rivers — Europe', sourceUrl: aareSource };
const coastline = { id: 'ne_50m_coastline.geojson', label: 'Coastline', scale: '1:50m',
  sourceUrl: 'https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/ne_50m_coastline.geojson' };
const budapest = { type: 'Countries:Settlement', id: 'Q1781', name: 'Budapest', fields: mapFields };
const cairo = { type: 'Countries:Settlement', id: 'Q85', name: 'Cairo' };
const hungary = { type: 'Countries:Country', id: 'Q28', name: 'Hungary',
  fields: mapFields };
const countrySource = 'https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/ne_10m_admin_0_map_subunits.geojson';
const unmatched = { type: 'Countries:Country', id: 'Q3', name: 'Unmatched country' };
const berlin = { type: 'Countries:Settlement', id: 'Q64', name: 'Berlin', fields: mapFields };
const aasiaat = { type: 'Countries:Settlement', id: 'Q211218', name: 'Aasiaat', fields: mapFields };
const anigobwi = { type: 'Countries:Settlement', id: 'Q125562036', name: 'Anigobwi', fields: mapFields };
const aasiaatSource = 'https://www.wikidata.org/w/rest.php/wikibase/v1/statements/q211218%24B344527A-FFEE-46BE-A4D5-B3F9D03E89CE';
const anigobwiSource = 'https://elevationmap.net/anigobwi-nr-1003971406';
const unmatchedSettlement = { type: 'Countries:Settlement', id: 'Q4', name: 'Unmatched settlement' };
const naturalEarthPoint = { label: 'Settlement point', url: 'https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-populated-places/' };
const pointSources = {
  [budapest.id]: naturalEarthPoint,
  [berlin.id]: naturalEarthPoint,
  [aasiaat.id]: { label: 'Wikidata coordinate (P625)', url: aasiaatSource },
  [anigobwi.id]: { label: 'ElevationMap', url: anigobwiSource }
};
const settlementLayers = [
  { resource: 'settlement-points.json', priority: 1, name: 'Natural Earth populated places', sourceUrl: naturalEarthPoint.url },
  { resource: 'settlement-coordinates.json', priority: 2, name: 'Wikidata coordinate (P625)', sourceUrl: 'https://www.wikidata.org/wiki/Property:P625' },
  { resource: 'reviewed-settlement-points.json', priority: 3, name: 'Reviewed settlement points', sourceUrl: 'https://example.test/reviewed-points' }
];

function naturalEarthAppearance(query) {
  const background = query.get('background') ?? 'plain';
  return {
    appearanceOptions: { backgrounds: [{ id: 'plain', label: 'Plain' },
      { id: 'shaded-relief', label: 'Shaded relief' }], placeNames: true },
    appearance: { background, placeNames: query.get('placeNames') === 'true' },
    background: background === 'shaded-relief' ? { url: 'data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E',
      width: 1024, height: 640, terrain: true } : undefined
  };
}

async function serveCards(page, requested, budapestStatus = 200, countryMap = null) {
  const cards = [danube, nile, aare, colorado, orion, orionBoundary, budapest, cairo, hungary, unmatched, berlin, aasiaat, anigobwi, unmatchedSettlement];
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url());
    const path = decodeURIComponent(url.pathname);
    if (path === '/api/domains') return route.fulfill({ json: [
      { name: 'Geography', types: [danube.type] },
      { name: 'Countries', types: [budapest.type, hungary.type] },
      { name: 'Constellations', types: [orion.type] },
      { name: 'IAU whole-sky map', types: [orionBoundary.type] }
    ] });
    if (path === '/api/viewables') {
      return route.fulfill({ json: cards.filter(card => card.type === url.searchParams.get('type')) });
    }
    if (path === '/api/groups') return route.fulfill({ json: null });
    if (path === '/api/map/Q28' && url.searchParams.get('type') === hungary.type) {
      expect(url.searchParams.get('field')).toBe('openMap');
      requested.push('map:Q28');
      return route.fulfill({ json: (typeof countryMap === 'function' ? countryMap(url.searchParams) : countryMap) ?? { viewBox: '0 0 1024 620',
        area: { fillPath: 'M 200 200 L 700 200 L 550 400 Z' },
        land: ['M 50 80 L 150 100 L 110 340 Z'], outsideFrame: [],
        source: { label: 'Natural Earth 1:10m · v5.1.2 · Public domain', url: countrySource } } });
    }
    const river = [aare, danube, nile].find(card => path === `/api/map/${card.id}`
      && url.searchParams.get('type') === card.type);
    if (river) {
      expect(url.searchParams.get('field')).toBe('openMap');
      expect(url.searchParams.has('extent')).toBe(false);
      requested.push(`map:${river.id}`);
      const drawnLayer = river === aare ? regionalRivers : globalRivers;
      if (url.searchParams.get('geometryLayer') && url.searchParams.get('geometryLayer') !== drawnLayer.resource) {
        return route.fulfill({ status: 404, json: { error: 'No map is available in this layer for this card.' } });
      }
      const overlayId = url.searchParams.get('overlay') ?? '';
      const overlay = overlayId === coastline.id ? {
        drawing: { url: 'data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E', width: 1024, height: 640 },
        source: { label: 'Coastline · 1:50m', url: coastline.sourceUrl }
      } : undefined;
      const style = naturalEarthAppearance(url.searchParams);
      return route.fulfill({ json: { viewBox: '0 0 1024 640', course: 'M100 500L400 320M400 320L600 250',
        ...style, appearance: { ...style.appearance, overlay: overlayId },
        overlayChoices: river === nile ? [coastline] : [], overlay,
        geometryLayers: [globalRivers, regionalRivers], geometryLayer: drawnLayer.resource,
        land: ['M 50 80 L 150 100 L 110 340 Z'],
        source: { label: 'River course', url: river === aare ? aareSource : danubeSource },
        contextSource: { label: 'Natural Earth boundaries', url: countrySource },
        context: river === danube ? [
          { card: { domain: 'Countries', type: 'Country', id: hungary.id }, name: hungary.name,
            outline: 'M 300 180 L 550 180 L 560 390 L 310 390 Z', viewBox: '250 140 500 320' },
          { card: { domain: 'Countries', type: 'Settlement', id: budapest.id }, name: budapest.name,
            point: [440, 256], viewBox: '390 215 128 80', source: naturalEarthPoint }
        ] : river === nile ? [
          { card: { domain: 'Countries', type: 'Settlement', id: cairo.id }, name: cairo.name,
            point: [440, 256], viewBox: '390 215 128 80' }
        ] : [] } });
    }
    if (path === '/api/map/Q8860' && url.searchParams.get('type') === orion.type) {
      expect(url.searchParams.get('field')).toBe('openMap');
      requested.push('map:Q8860');
      return route.fulfill({ json: { viewBox: '0 0 400 220',
        background: { url: 'data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E', width: 400, height: 220 },
        area: { fillPath: 'M100 150L150 100L150 150Z', boundaryPath: 'M100 150L150 100L150 150Z' },
        source: { label: 'IAU whole-sky map', url: skySource }, sourceCard: orionBoundary } });
    }
    const mappedSettlement = [budapest, berlin, aasiaat, anigobwi].find(card => path === `/api/map/${card.id}`
      && url.searchParams.get('type') === card.type);
    if (mappedSettlement) {
      expect(url.searchParams.get('field')).toBe('openMap');
      expect(url.searchParams.has('extent')).toBe(false);
      requested.push(`map:${mappedSettlement.id}`);
      const style = naturalEarthAppearance(url.searchParams);
      const geometryLayer = url.searchParams.get('geometryLayer') ?? '';
      if (geometryLayer === 'reviewed-settlement-points.json' && mappedSettlement === budapest) {
        return route.fulfill({ status: 404, json: { error: 'No map is available in this layer for this card.' } });
      }
      const alternate = mappedSettlement === budapest && geometryLayer === 'settlement-coordinates.json';
      const source = alternate ? { label: 'Wikidata coordinate (P625)', url: 'https://example.test/budapest-coordinate' }
        : pointSources[mappedSettlement.id];
      const contextSource = { label: 'Natural Earth boundaries', url: countrySource };
      return route.fulfill({ json: { viewBox: '0 0 1024 640', point: [alternate ? 560 : 512, 320],
        land: ['M 50 80 L 150 100 L 110 340 Z'], source, contextSource,
        geometryLayers: settlementLayers, geometryLayer: geometryLayer || settlementLayers[
          mappedSettlement === aasiaat ? 1 : mappedSettlement === anigobwi ? 2 : 0].resource,
        presentation: {
          fields: [{ name: 'map', kind: 'map-drawing' }, { name: 'source', kind: 'link', ...source },
            { name: 'contextSource', kind: 'link', ...contextSource }],
          fieldTabs: [{ name: 'Map', fields: ['map'] }, { name: 'Details', fields: ['source', 'contextSource'] }]
        },
        ...style,
        placeLabels: style.appearance.placeNames ? [{ text: 'Szentendre', x: 550, y: 200 }] : []
      } });
    }
    const card = cards.find(card => path === `/api/viewable/${card.type}/${card.id}`);
    if (!card) return route.fulfill({ status: 404 });
    requested.push(card.id);
    if (card === budapest && budapestStatus !== 200) return route.fulfill({ status: budapestStatus });
    return route.fulfill({ json: { fields: [], ...card } });
  });
}

test('Hungary offers the three map frames and keeps relief and place names on Back', async ({ page }) => {
  const choices = [];
  await serveCards(page, [], 200, (query) => {
    const extent = query.get('extent') ?? 'country';
    const background = query.get('background') ?? 'plain';
    const placeNames = query.get('placeNames') === 'true';
    choices.push([extent, background, placeNames]);
    return {
      extent, extents: [
        { id: 'country', label: 'Country' }, { id: 'continent', label: 'Continent' }, { id: 'world', label: 'World' }
      ],
      appearanceOptions: { backgrounds: [
        { id: 'plain', label: 'Plain' }, { id: 'shaded-relief', label: 'Shaded relief' }
      ], placeNames: true },
      appearance: { background, placeNames },
      viewBox: { country: '0 0 1024 620', continent: '0 0 1024 830', world: '0 0 1024 512' }[extent],
      area: { fillPath: 'M 200 200 L 700 200 L 550 400 Z' }, land: [],
      background: background === 'shaded-relief' ? { url: 'data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E',
        width: 1024, height: 620, terrain: true } : undefined,
      placeLabels: placeNames ? [{ text: 'Budapest', x: 410, y: 240 }] : [],
      presentation: { fields: [{ name: 'map', kind: 'map-drawing' }] }
    };
  });
  await page.goto('/?type=Countries%3ACountry&id=Q28');
  await page.getByRole('button', { name: 'Open map', exact: true }).click();
  const map = page.getByRole('region', { name: 'Hungary map' });
  await expect(map.getByRole('button', { name: 'Country', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await map.getByRole('button', { name: 'Continent', exact: true }).click();
  await expect(map.locator('svg')).toHaveAttribute('viewBox', '0 0 1024 830');
  await map.getByRole('combobox', { name: 'Backgrounds' }).selectOption('shaded-relief');
  await expect(map.locator('svg image')).toBeVisible();
  await map.getByRole('checkbox', { name: 'Place names' }).check();
  await expect(map.getByText('Budapest', { exact: true })).toBeVisible();
  await map.getByRole('button', { name: 'World', exact: true }).click();
  await expect(map.locator('svg')).toHaveAttribute('viewBox', '0 0 1024 512');
  await map.getByRole('link', { name: 'Open Hungary card' }).locator('path').click();
  await expect(map).toHaveCount(0);
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(map.getByRole('button', { name: 'World', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await expect(map.getByRole('combobox', { name: 'Backgrounds' })).toHaveValue('shaded-relief');
  await expect(map.getByRole('checkbox', { name: 'Place names' })).toBeChecked();
  expect(choices).toEqual([
    ['country', 'plain', false], ['continent', 'plain', false], ['continent', 'shaded-relief', false],
    ['continent', 'shaded-relief', true], ['world', 'shaded-relief', true]
  ]);
});

test('Browse map uses the configured tab order and draws only the selected fields', async ({ page }) => {
  const drawing = { name: 'map', kind: 'map-drawing' };
  const source = { name: 'source', kind: 'link', url: countrySource, label: 'Boundaries' };
  await serveCards(page, [], 200, {
    viewBox: '0 0 1024 620', area: { fillPath: 'M 200 200 L 700 200 L 550 400 Z' }, land: [],
    source: { label: 'Raw map attribution', url: countrySource },
    presentation: {
      fields: [drawing, source, { name: 'bounds', kind: 'text', value: '16, 45, 23, 49' }],
      fieldTabs: [{ name: 'Evidence', fields: ['source', 'bounds'] }, { name: 'Drawing', fields: ['map'] }]
    }
  });
  await page.goto(`/?${new URLSearchParams({ type: hungary.type, id: hungary.id })}`);
  await page.getByRole('button', { name: 'Open map', exact: true }).click();
  const map = page.getByRole('region', { name: 'Hungary map' });
  const evidence = map.getByRole('tab', { name: 'Evidence' });
  const drawingTab = map.getByRole('tab', { name: 'Drawing' });
  await expect(map.getByRole('tab')).toHaveText(['Evidence', 'Drawing']);
  await expect(evidence).toHaveAttribute('aria-selected', 'true');
  await expect(map.getByRole('link', { name: 'Boundaries' })).toHaveAttribute('href', countrySource);
  await expect(map.getByText('16, 45, 23, 49')).toBeVisible();
  await expect(map.getByText('Raw map attribution')).toHaveCount(0);
  await expect(map.locator('svg')).toHaveCount(0);
  await evidence.focus();
  await page.keyboard.press('ArrowRight');
  await expect(drawingTab).toHaveAttribute('aria-selected', 'true');
  await expect(map.locator('svg')).toHaveAttribute('viewBox', '0 0 1024 620');
  await expect(map.getByRole('link', { name: 'Boundaries' })).toHaveCount(0);
  const countryLink = map.getByRole('link', { name: 'Open Hungary card' });
  await countryLink.locator('path').click();
  await expect(map).toHaveCount(0);
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(drawingTab).toHaveAttribute('aria-selected', 'true');
  await expect(countryLink).toBeFocused();
});

test('a configured map view can show details with the drawing unticked', async ({ page }) => {
  await serveCards(page, [], 200, {
    presentation: {
      fields: [{ name: 'isoCode', kind: 'text', value: 'HU' }],
      fieldTabs: [{ name: 'Details', fields: ['isoCode'] }]
    }
  });
  await page.goto(`/?${new URLSearchParams({ type: hungary.type, id: hungary.id })}`);
  await page.getByRole('button', { name: 'Open map', exact: true }).click();
  const map = page.getByRole('region', { name: 'Hungary map' });
  await expect(map.getByRole('tabpanel', { name: 'Details' }).getByText('HU', { exact: true })).toBeVisible();
  await expect(map.locator('svg')).toHaveCount(0);
});

test('a configured sky map opens its region and Back returns to the constellation', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto('/?type=Constellations%3AConstellation&id=Q8860');
  const title = page.locator('main .card.heading > .title:visible');
  const openMap = page.getByRole('button', { name: 'Open map', exact: true });
  await openMap.click();

  const map = page.getByRole('region', { name: 'Orion map' });
  await expect(map.locator('svg')).toHaveAttribute('viewBox', '0 0 400 220');
  await expect(map.getByRole('link', { name: 'IAU whole-sky map' })).toHaveAttribute('href', skySource);
  await expect(map.getByRole('link', { name: 'Open Orion card' }).locator('.region-fill')).toBeVisible();
  await expect(map.getByRole('link', { name: 'Boundaries' })).toHaveCount(0);
  const sourceCard = map.getByRole('link', { name: 'Boundary record' });
  await sourceCard.click();
  await expect(title.locator('.name')).toHaveText('ORI');
  await expect(title.locator('.badge')).toHaveText('ConstellationBoundary');
  const back = page.getByRole('button', { name: '← Back', exact: true });
  await back.click();
  await expect(map).toBeVisible();
  await expect(sourceCard).toBeFocused();
  await back.click();
  await expect(title.locator('.name')).toHaveText('Orion');
  await expect(openMap).toBeFocused();
  expect(requested).toEqual(['Q8860', 'map:Q8860', 'ORI']);
});

test('a matched River uses the shared map and Back restores its River card', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto('/?type=Geography%3ARiver&id=Q1675');
  const title = page.locator('main .card.heading > .title:visible');
  const openMap = page.getByRole('button', { name: 'Open map', exact: true });
  await openMap.click();

  const map = page.getByRole('region', { name: 'Aare map' });
  await expect(map.getByRole('link', { name: 'River course' })).toHaveAttribute('href', aareSource);
  await expect(map.getByRole('link', { name: 'Open Aare card' }).locator('.river'))
    .toHaveAttribute('d', 'M100 500L400 320M400 320L600 250');
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Aare');
  await expect(title.locator('.badge')).toHaveText('River');
  await expect(openMap).toBeFocused();
  expect(requested).toEqual(['Q1675', 'map:Q1675']);

  await page.getByRole('button', { name: 'Colorado River', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Colorado River');
  await expect(openMap).toHaveCount(0);
});

test('a matched Settlement opens at its point and Back restores its original card', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto('/?type=Countries%3ASettlement&id=Q64');
  const title = page.locator('main .card.heading > .title:visible');
  const openMap = page.getByRole('button', { name: 'Open map', exact: true });
  await expect(openMap).toBeVisible();
  expect(requested).toEqual(['Q64']);
  await openMap.click();

  const map = page.getByRole('region', { name: 'Berlin map' });
  await expect(map.locator('svg')).toHaveAttribute('viewBox', '0 0 1024 640');
  const marker = map.getByRole('link', { name: 'Open Berlin card' }).locator('circle.marker');
  await expect(marker).toHaveAttribute('cx', '512');
  await expect(marker).toHaveAttribute('cy', '320');
  await map.getByRole('tab', { name: 'Details' }).click();
  await expect(map.getByRole('tabpanel', { name: 'Details' }).getByRole('link', { name: naturalEarthPoint.label })).toBeVisible();
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Berlin');
  await expect(title.locator('.badge')).toHaveText('Settlement');
  await expect(openMap).toBeFocused();
  expect(requested).toEqual(['Q64', 'map:Q64']);

  await page.getByRole('button', { name: 'Unmatched settlement', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Unmatched settlement');
  await expect(openMap).toHaveCount(0);
});

for (const card of [aasiaat, anigobwi]) {
  test(`${card.name}'s fallback map links its coordinate source and Back restores its card`, async ({ page }) => {
    const requested = [];
    await serveCards(page, requested);
    await page.goto(`/?${new URLSearchParams({ type: card.type, id: card.id })}`);
    const title = page.locator('main .card.heading > .title:visible');
    const openMap = page.getByRole('button', { name: 'Open map', exact: true });
    await openMap.click();

    const map = page.getByRole('region', { name: `${card.name} map` });
    const marker = map.getByRole('link', { name: `Open ${card.name} card` }).locator('circle.marker');
    await expect(marker).toHaveAttribute('cx', '512');
    await expect(marker).toHaveAttribute('cy', '320');
    await map.getByRole('tab', { name: 'Details' }).click();
    const source = pointSources[card.id];
    const details = map.getByRole('tabpanel', { name: 'Details' });
    await expect(details.getByRole('link', { name: source.label })).toHaveAttribute('href', source.url);
    await expect(details.getByRole('link', { name: 'Natural Earth boundaries' })).toHaveAttribute('href', countrySource);
    await page.getByRole('button', { name: '← Back', exact: true }).click();
    await expect(title.locator('.name')).toHaveText(card.name);
    await expect(openMap).toBeFocused();
    expect(requested).toEqual([card.id, `map:${card.id}`]);
  });
}

test('Hungary opens its configured Natural Earth map and Back restores the card', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto('/?type=Countries%3ACountry&id=Q28');
  const title = page.locator('main .card.heading > .title:visible');
  const openMap = page.locator('main .card.heading .field:visible')
    .filter({ hasText: 'openMap' }).getByRole('button', { name: 'Open map', exact: true });
  await expect(openMap).toBeVisible();
  expect(requested).toEqual(['Q28']);
  await openMap.click();

  const map = page.getByRole('region', { name: 'Hungary map' });
  await expect(map.getByRole('link', { name: /Natural Earth 1:10m/ })).toHaveAttribute('href', countrySource);
  await expect(map.locator('svg')).toHaveAttribute('viewBox', '0 0 1024 620');
  await expect(map.getByRole('link', { name: 'Open Hungary card' }).locator('.boundary')).toBeVisible();
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Hungary');
  await expect(openMap).toBeFocused();
  expect(requested).toEqual(['Q28', 'map:Q28']);

  await page.getByRole('button', { name: 'Unmatched country', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Unmatched country');
  await expect(openMap).toHaveCount(0);
});

test('saved river links open their cards and Back restores the selected map extent', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto('/?type=Geography%3ARiver&id=Q1653');

  await page.getByRole('button', { name: 'Open map', exact: true }).click();
  const map = page.getByRole('region', { name: 'Danube map' });
  const point = map.getByRole('link', { name: 'Open Budapest card' });
  await expect(map.getByRole('link', { name: 'Open Hungary card' })).toBeVisible();
  await expect(map.getByRole('link', { name: 'River course' })).toHaveAttribute('href', danubeSource);
  await expect(map.getByRole('link', { name: 'Open Danube card' }).locator('.river'))
    .toHaveAttribute('d', 'M100 500L400 320M400 320L600 250');
  const extent = map.getByRole('button', { name: 'Hungary', exact: true });
  const geometry = map.locator('svg');
  await expect(map.getByRole('button', { name: 'Full course', exact: true }))
    .toHaveAttribute('aria-pressed', 'true');
  const initialViewport = await geometry.getAttribute('viewBox');
  await extent.click();
  const focusedViewport = await geometry.getAttribute('viewBox');
  expect(focusedViewport).not.toBe(initialViewport);
  await map.getByRole('combobox', { name: 'Backgrounds' }).selectOption('shaded-relief');
  await expect(geometry.locator('image')).toBeVisible();
  await expect(geometry).toHaveAttribute('viewBox', focusedViewport);

  await point.locator('circle.marker').click();
  const title = page.locator('main .card.heading > .title:visible');
  await expect(title.locator('.name')).toHaveText('Budapest');
  await expect(title.locator('.badge')).toHaveText('Settlement');
  await expect(page.getByRole('combobox', { name: 'Class', exact: true })).toHaveValue(budapest.type);
  await expect(map).toHaveCount(0);

  const back = page.getByRole('button', { name: '← Back', exact: true });
  await back.click();
  await expect(extent).toHaveAttribute('aria-pressed', 'true');
  await expect(geometry).toHaveAttribute('viewBox', focusedViewport);
  await expect(point).toBeFocused();
  await back.click();
  await expect(title.locator('.name')).toHaveText('Danube');
  expect(requested).toEqual(['Q1653', 'map:Q1653', 'map:Q1653', 'Q1781']);
});

test('Budapest opens its configured point map and Back restores its card', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto(`/?${new URLSearchParams({ type: budapest.type, id: budapest.id })}`);
  const title = page.locator('main .card.heading > .title:visible');
  const openMap = page.getByRole('button', { name: 'Open map', exact: true });
  await expect(openMap).toBeVisible();
  expect(requested).toEqual(['Q1781']);
  await openMap.click();

  const map = page.getByRole('region', { name: 'Budapest map' });
  const backgrounds = map.getByRole('combobox', { name: 'Backgrounds' });
  const layers = map.getByRole('combobox', { name: 'Layers' });
  await expect(backgrounds).toBeVisible();
  await expect(layers.getByRole('option')).toHaveText(settlementLayers.map(layer => layer.name));
  await expect(layers).toHaveValue('settlement-points.json');
  const backgroundBounds = await backgrounds.boundingBox();
  const layerBounds = await layers.boundingBox();
  expect(layerBounds.x).toBeGreaterThan(backgroundBounds.x + backgroundBounds.width);
  expect(layerBounds.y).toBeCloseTo(backgroundBounds.y);
  expect(layerBounds.height).toBeCloseTo(backgroundBounds.height);
  const marker = map.getByRole('link', { name: 'Open Budapest card' }).locator('.marker');
  await expect(marker).toHaveAttribute('cx', '512');
  await layers.selectOption('settlement-coordinates.json');
  await expect(marker).toHaveAttribute('cx', '560');
  await expect(layers).toHaveValue('settlement-coordinates.json');
  await layers.selectOption('reviewed-settlement-points.json');
  await expect(page.getByRole('alert')).toHaveText('No map in this layer for Budapest.');
  await expect(layers).toHaveValue('settlement-coordinates.json');
  await expect(marker).toHaveAttribute('cx', '560');
  await expect(map.getByRole('group', { name: 'Map extent' })).toHaveCount(0);
  await backgrounds.selectOption('shaded-relief');
  await expect(map.locator('svg image')).toBeVisible();
  await map.getByRole('checkbox', { name: 'Place names' }).check();
  await expect(map.getByText('Szentendre', { exact: true })).toBeVisible();
  await expect(marker).toHaveAttribute('cx', '560');
  await map.getByRole('tab', { name: 'Details' }).click();
  await expect(layers).toHaveCount(0);
  const details = map.getByRole('tabpanel', { name: 'Details' });
  await expect(details.getByRole('link', { name: 'Wikidata coordinate (P625)' })).toHaveAttribute('href', 'https://example.test/budapest-coordinate');
  await expect(details.getByRole('link', { name: 'Natural Earth boundaries' })).toHaveAttribute('href', countrySource);

  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(title.locator('.name')).toHaveText('Budapest');
  await expect(openMap).toBeFocused();
  expect(requested).toEqual(['Q1781', 'map:Q1781', 'map:Q1781', 'map:Q1781', 'map:Q1781', 'map:Q1781']);
});

test('Nile pans its loaded map, keeps links clickable and restores the panned view on Back', async ({ page }) => {
  const requested = [];
  await serveCards(page, requested);
  await page.goto(`/?${new URLSearchParams({ type: nile.type, id: nile.id })}`);
  const firstMap = page.waitForRequest(request => new URL(request.url()).pathname === '/api/map/Q3392');
  await page.getByRole('button', { name: 'Open map', exact: true }).click();
  expect(new URL((await firstMap).url()).searchParams.has('geometryLayer')).toBe(false);
  const map = page.getByRole('region', { name: 'Nile map' });
  const layers = map.getByRole('combobox', { name: 'Layers' });
  await expect(layers.getByRole('option')).toHaveText([globalRivers.name, regionalRivers.name]);
  await expect(layers).toHaveValue(globalRivers.resource);
  const svg = map.locator('svg');
  const river = svg.locator('.river');
  await expect(svg).toHaveAttribute('viewBox', '0 0 1024 640');
  await map.getByRole('combobox', { name: 'Overlays' }).selectOption(coastline.id);
  const layerImage = svg.locator('image.overlay');
  await expect(layerImage).toBeVisible();
  const layerUrl = await layerImage.getAttribute('href');
  await expect(map.getByRole('link', { name: 'Coastline · 1:50m' })).toHaveAttribute('href', coastline.sourceUrl);
  const path = await river.getAttribute('d');
  const zoom = map.getByRole('group', { name: 'Map zoom' });
  await zoom.getByRole('button', { name: 'Zoom in' }).click();
  await expect.poll(async () => (await svg.getAttribute('viewBox')).split(' ').map(Number))
    .toEqual([expect.closeTo(102.4), 64, expect.closeTo(819.2), 512]);
  await expect(river).toHaveAttribute('d', path);
  await expect(layerImage).toHaveAttribute('href', layerUrl);
  await zoom.getByRole('button', { name: 'Zoom out' }).click();
  await expect(svg).toHaveAttribute('viewBox', '0 0 1024 640');

  await map.getByRole('button', { name: 'Cairo', exact: true }).click();
  await expect(svg).toHaveAttribute('viewBox', '390 215 128 80');
  await zoom.getByRole('button', { name: 'Zoom in' }).click();
  const centeredCairo = await svg.getAttribute('viewBox');
  const cairoLink = map.getByRole('link', { name: 'Open Cairo card' });
  const cairoMarker = cairoLink.locator('.marker');
  await dragFrom(page, cairoMarker, 62, 33);
  await expect(svg).not.toHaveAttribute('viewBox', centeredCairo);
  const pannedCairo = await svg.getAttribute('viewBox');
  await expect(layerImage).toHaveAttribute('href', layerUrl);
  await expect(river).toHaveAttribute('d', path);
  await cairoMarker.click();
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(svg).toHaveAttribute('viewBox', pannedCairo);
  await expect(zoom.getByRole('button', { name: 'Reset zoom' })).toHaveText('125%');
  await map.getByRole('combobox', { name: 'Backgrounds' }).selectOption('shaded-relief');
  await expect(svg.locator('image:not(.overlay)')).toBeVisible();
  await expect(svg).toHaveAttribute('viewBox', pannedCairo);
  await zoom.getByRole('button', { name: 'Reset zoom' }).click();
  await expect(svg).toHaveAttribute('viewBox', '390 215 128 80');
  await zoom.getByRole('button', { name: 'Zoom in' }).click();
  await expect(svg).toHaveAttribute('viewBox', centeredCairo);
  await dragFrom(page, cairoMarker, 62, 33);
  await expect(svg).not.toHaveAttribute('viewBox', centeredCairo);
  await map.getByRole('button', { name: 'Full course', exact: true }).click();
  await expect(svg).toHaveAttribute('viewBox', '0 0 1024 640');
  await zoom.getByRole('button', { name: 'Zoom in' }).click();
  await expect.poll(async () => (await svg.getAttribute('viewBox')).split(' ').map(Number))
    .toEqual([expect.closeTo(102.4), 64, expect.closeTo(819.2), 512]);
  await expect(map.getByRole('link', { name: 'River course' })).toHaveAttribute('href', danubeSource);
  await expect(layers).toHaveValue(globalRivers.resource);
  await layers.selectOption(regionalRivers.resource);
  await expect(page.getByRole('alert')).toHaveText('No map in this layer for Nile.');
  await expect(layers).toHaveValue(globalRivers.resource);
  await expect(river).toHaveAttribute('d', path);
  expect(requested).toEqual(['Q3392', 'map:Q3392', 'map:Q3392', 'Q85', 'map:Q3392', 'map:Q3392']);
});

async function dragFrom(page, target, dx, dy) {
  await target.scrollIntoViewIfNeeded();
  const box = await target.boundingBox();
  const x = box.x + box.width / 2;
  const y = box.y + box.height / 2;
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + dx, y + dy, { steps: 6 });
  await page.mouse.up();
}

test('a failed map link keeps the current map available', async ({ page }) => {
  await serveCards(page, [], 503);
  await page.goto('/?type=Geography%3ARiver&id=Q1653');
  await page.getByRole('button', { name: 'Open map', exact: true }).click();
  const map = page.getByRole('region', { name: 'Danube map' });
  await map.getByRole('link', { name: 'Open Budapest card' }).locator('circle.marker').click();
  await expect(page.getByRole('alert')).toHaveText('Could not open the Budapest card.');
  await expect(map.getByRole('link', { name: 'Open Budapest card' })).toBeVisible();
  await page.getByRole('button', { name: '← Back', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Open map', exact: true })).toBeVisible();
});
