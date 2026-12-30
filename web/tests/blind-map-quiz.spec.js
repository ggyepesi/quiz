import { expect, test } from '@playwright/test';

/** Play lists each domain folded under its name and quiz count; open it to reach its quizzes. */
const openDomain = (page, domain) =>
  page.getByRole('button', { name: new RegExp(`^${domain} \\(\\d+\\)$`) }).click();


const drawing = {
  viewBox: '0 0 120 80',
  layer: '/api/saved-quizzes/map-layer?run=fixture&layer=0',
  feature: { kind: 'boundary', path: 'M20 20H80V60H20Z' }
};

const cluePath = '/api/saved-quizzes/map-clue';
const layerPath = '/api/saved-quizzes/map-layer';
const layer = {
  land: ['M0 0H120V80H0Z'],
  background: { url: 'data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E',
    width: 120, height: 80, terrain: true }
};
const prompt = (question) => ({
  kind: 'blind-map', name: 'Blind map', url: `${cluePath}?run=fixture&question=${question}`
});

for (const mode of ['ABCD', 'LIST']) test(`Configure saves map appearance and ${mode} loads and retries its clue`, async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const type = 'Countries:Country';
  const domains = [{ name: 'Countries', types: [type] }];
  const formats = [{ mode, label: mode, defaultSize: 10, min: 1, ...(mode === 'LIST' ? { max: 50 } : {}) }];
  let saved;
  let attempts = 0;
  let layerAttempts = 0;
  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/quiz-setup':
        return route.fulfill({ json: { domains, formats } });
      case '/api/fields':
        return route.fulfill({ json: [{ name: '@view:display', label: 'Display label', kind: 'text' },
          { name: 'flag', label: 'Flag', kind: 'image' },
          { name: 'openMap', kind: 'on-demand', mapOptions: { field: 'openMap', defaultExtent: 'country',
            defaultAppearance: { background: 'plain', placeNames: false }, extents: [
              { id: 'country', label: 'Country' }, { id: 'continent', label: 'Continent' }, { id: 'world', label: 'World' }
            ], appearanceOptions: { backgrounds: [
              { id: 'plain', label: 'Plain' }, { id: 'shaded-relief', label: 'Shaded relief' }
            ], placeNames: true } } }] });
      case '/api/groups':
        return route.fulfill({ json: null });
      case '/api/dimensions':
        return route.fulfill({ json: [] });
      case '/api/quiz-setup/save': {
        const { quiz } = route.request().postDataJSON();
        expect(quiz.mapClue).toEqual({ field: 'openMap', extent: 'continent', background: 'shaded-relief', placeNames: true });
        expect(quiz.queryFields).toEqual(['openMap']);
        expect(quiz.answerFields).toEqual(['@view:display']);
        saved = quiz;
        return route.fulfill({ status: 201, json: { quiz, count: 1 } });
      }
      case '/api/saved-quizzes':
        return route.fulfill({ json: saved ? [{ domain: 'Countries', quizzes: [saved] }] : [] });
      case '/api/saved-quizzes/play':
        return route.fulfill({ json: { ask: 'Display label', questions: [
          { prompts: [prompt(0)],
            options: ['Hungary', 'Slovakia'], answer: 'Hungary' }
        ], choices: ['Hungary', 'Slovakia'].map(value => ({ value, label: value })) } });
      case cluePath:
        return ++attempts === 1
          ? route.fulfill({ status: 503, json: { error: 'Could not load the map clue.' } })
          : route.fulfill({ json: { ...drawing, viewBox: '0 0 1024 620',
            feature: { kind: 'boundary', path: 'M350 120H800V500H350Z' },
            placeLabels: [{ text: 'Bratislava', x: 120, y: 100 }, { text: 'Devín', x: 200, y: 100 }] } });
      case layerPath:
        return ++layerAttempts === 1
          ? route.fulfill({ status: 503, json: { error: 'Could not load the background.' } })
          : route.fulfill({ json: layer });
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/configure');
  await page.getByRole('checkbox', { name: 'Query field Flag', exact: true }).uncheck();
  await page.getByRole('checkbox', { name: 'Query field openMap', exact: true }).check();
  await expect(page.getByRole('combobox', { name: 'Map extent', exact: true })).toHaveValue('country');
  await expect(page.getByRole('checkbox', { name: 'Answer field openMap', exact: true })).toHaveCount(0);
  await page.getByRole('combobox', { name: 'Map extent', exact: true }).selectOption({ label: 'Continent' });
  await page.getByRole('combobox', { name: 'Backgrounds', exact: true }).selectOption('shaded-relief');
  await page.getByRole('checkbox', { name: 'Place names', exact: true }).check();
  await page.getByRole('textbox', { name: 'Quiz name' }).fill('Countries on a map');
  await page.getByLabel('Editor password').fill('editor');
  await page.getByRole('button', { name: 'Check and save quiz' }).click();
  await expect(page.getByRole('status')).toContainText('Saved “Countries on a map”');
  expect(attempts).toBe(0);
  await page.getByRole('main').getByRole('link', { name: 'Play quizzes' }).click();
  await openDomain(page, 'Countries');
  await page.getByRole('button', { name: 'Play Countries on a map', exact: true }).click();
  await expect(page.getByText('Couldn’t load the map clue.')).toBeVisible();
  await page.getByRole('button', { name: 'Retry map' }).click();
  await expect(page.getByText('Couldn’t load the map clue.')).toBeVisible();
  await page.getByRole('button', { name: 'Retry map' }).click();
  await expect(page.getByRole('img', { name: 'Blind map' })).toBeVisible();
  await expect(page.getByRole('img', { name: 'Blind map' }).locator('image')).toBeVisible();
  const placeName = page.getByText('Bratislava', { exact: true });
  await expect.poll(async () => (await placeName.boundingBox())?.height).toBeGreaterThan(10);
  await expect(page.getByText('Devín', { exact: true })).toHaveCount(0);
  expect(attempts).toBe(3);
  expect(layerAttempts).toBe(2);
  await page.getByRole('button', { name: 'Zoom image' }).click();
  await expect(page.getByRole('img', { name: 'Blind map' })).toHaveCount(2);
  await expect.poll(async () => (await placeName.last().boundingBox())?.height).toBeGreaterThan(10);
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: 'Hungary', exact: true })).toBeVisible();
});

test('a 50-question List loads only the active clue and fetches terrain once', async ({ page }) => {
  const questions = Array.from({ length: 50 }, (_, index) => ({
    prompts: [prompt(index)], answer: index ? 'Slovakia' : 'Hungary'
  }));
  const choices = ['Hungary', 'Slovakia'].map(value => ({ value, label: value }));
  const requests = [];
  let layerRequests = 0;
  let releaseFirst;
  const firstClue = new Promise(resolve => { releaseFirst = resolve; });
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/quiz-setup':
        return route.fulfill({ json: { formats: [{ mode: 'LIST', label: 'List' }] } });
      case '/api/saved-quizzes':
        return route.fulfill({ json: [{ domain: 'Countries', quizzes: [
          { name: 'World maps', className: 'Country', mode: 'LIST' }
        ] }] });
      case '/api/saved-quizzes/play':
        return route.fulfill({ json: { ask: 'Country', questions, choices } });
      case cluePath: {
        const index = Number(url.searchParams.get('question'));
        requests.push(index);
        if (index === 0) await firstClue;
        return route.fulfill({ json: { ...drawing, viewBox: `${index} 0 120 80` } });
      }
      case layerPath:
        layerRequests++;
        return route.fulfill({ json: layer });
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/play');
  expect(requests).toEqual([]);
  await openDomain(page, 'Countries');
  await page.getByRole('button', { name: 'Play World maps', exact: true }).click();
  try {
    await expect(page.getByText('Question 1 of 50')).toBeVisible();
    await expect(page.getByText('Loading map clue…')).toBeVisible();
    await expect(page.getByRole('searchbox', { name: 'Search answers' })).toBeVisible();
    await expect.poll(() => requests).toEqual([0]);
  } finally {
    releaseFirst();
  }
  const map = page.getByRole('img', { name: 'Blind map' });
  await expect(map).toHaveAttribute('viewBox', '0 0 120 80');
  await page.getByRole('button', { name: 'Hungary', exact: true }).click();
  await page.getByRole('button', { name: 'Next', exact: true }).click();
  await expect(page.getByText('Question 2 of 50')).toBeVisible();
  await expect(map).toHaveAttribute('viewBox', '1 0 120 80');
  await expect(map.locator('image')).toBeVisible();
  expect(requests).toEqual([0, 1]);
  expect(layerRequests).toBe(1);
});
