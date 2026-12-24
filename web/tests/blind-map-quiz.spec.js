import { expect, test } from '@playwright/test';

const drawing = {
  viewBox: '0 0 120 80',
  land: '/api/saved-quizzes/map-land?run=fixture&layer=0',
  feature: { kind: 'boundary', path: 'M20 20H80V60H20Z' }
};

const cluePath = '/api/saved-quizzes/map-clue';
const landPath = '/api/saved-quizzes/map-land';
const land = ['M0 0H120V80H0Z'];
const prompt = (question) => ({
  kind: 'blind-map', name: 'Blind map', url: `${cluePath}?run=fixture&question=${question}`
});

test('Configure saves the chosen extent and ABCD loads and retries its blind map', async ({ page }) => {
  const type = 'Countries:Country';
  const domains = [{ name: 'Countries', types: [type] }];
  const formats = [{ mode: 'ABCD', label: 'ABCD', defaultSize: 10, min: 1, max: 50 }];
  let saved;
  let attempts = 0;
  let landAttempts = 0;
  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/quiz-setup':
        return route.fulfill({ json: url.searchParams.get('type') === type
          ? { mapClue: { field: 'openMap', extents: [
            { id: 'country', label: 'Country' }, { id: 'continent', label: 'Continent' }, { id: 'world', label: 'World' }
          ] } } : { domains, formats } });
      case '/api/fields':
        return route.fulfill({ json: [{ name: '@view:display', label: 'Display label', kind: 'text' },
          { name: 'flag', label: 'Flag', kind: 'image' }] });
      case '/api/groups':
        return route.fulfill({ json: null });
      case '/api/dimensions':
        return route.fulfill({ json: [] });
      case '/api/quiz-setup/save': {
        const { quiz } = route.request().postDataJSON();
        expect(quiz.mapClue).toEqual({ field: 'openMap', extent: 'continent' });
        expect(quiz.queryFields).toEqual([]);
        expect(quiz.answerFields).toEqual(['@view:display']);
        saved = quiz;
        return route.fulfill({ status: 201, json: { quiz, count: 1 } });
      }
      case '/api/saved-quizzes':
        return route.fulfill({ json: [{ domain: 'Countries', quizzes: [saved] }] });
      case '/api/saved-quizzes/play':
        return route.fulfill({ json: { ask: 'Display label', questions: [
          { prompts: [prompt(0)],
            options: ['Hungary', 'Slovakia'], answer: 'Hungary' }
        ] } });
      case cluePath:
        return ++attempts === 1
          ? route.fulfill({ status: 503, json: { error: 'Could not load the map clue.' } })
          : route.fulfill({ json: drawing });
      case landPath:
        return ++landAttempts === 1
          ? route.fulfill({ status: 503, json: { error: 'Could not load the background.' } })
          : route.fulfill({ json: land });
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/configure');
  await page.getByRole('combobox', { name: 'Question', exact: true }).selectOption('map');
  await page.getByRole('combobox', { name: 'Map extent', exact: true }).selectOption({ label: 'Continent' });
  await page.getByRole('textbox', { name: 'Quiz name' }).fill('Countries on a map');
  await page.getByLabel('Editor password').fill('editor');
  await page.getByRole('button', { name: 'Check and save quiz' }).click();
  await expect(page.getByRole('status')).toContainText('Saved “Countries on a map”');
  expect(attempts).toBe(0);
  await page.getByRole('main').getByRole('link', { name: 'Play quizzes' }).click();
  await page.getByRole('button', { name: 'Countries on a map Country', exact: true }).click();
  await expect(page.getByText('Couldn’t load the map clue.')).toBeVisible();
  await page.getByRole('button', { name: 'Retry map' }).click();
  await expect(page.getByText('Couldn’t load the map clue.')).toBeVisible();
  await page.getByRole('button', { name: 'Retry map' }).click();
  await expect(page.getByRole('img', { name: 'Blind map' })).toBeVisible();
  expect(attempts).toBe(3);
  expect(landAttempts).toBe(2);
  await page.getByRole('button', { name: 'Zoom image' }).click();
  await expect(page.getByRole('img', { name: 'Blind map' })).toHaveCount(2);
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: 'Hungary', exact: true })).toBeVisible();
});

test('a 50-question List loads only the current clue and loads the next one on Next', async ({ page }) => {
  const questions = Array.from({ length: 50 }, (_, index) => ({
    prompts: [prompt(index)], answer: index ? 'Slovakia' : 'Hungary'
  }));
  const choices = ['Hungary', 'Slovakia'].map(value => ({ value, label: value }));
  const requests = [];
  let landRequests = 0;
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
      case landPath:
        landRequests++;
        return route.fulfill({ json: land });
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/play');
  expect(requests).toEqual([]);
  await page.getByRole('button', { name: 'World maps Country', exact: true }).click();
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
  expect(requests).toEqual([0, 1]);
  expect(landRequests).toBe(1);
});
