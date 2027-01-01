import { test, expect } from '@playwright/test';

/** Play lists each domain folded under its name and quiz count; open it to reach its quizzes. */
const openDomain = (page, domain) =>
  page.getByRole('button', { name: new RegExp(`^${domain} \\(\\d+\\)$`) }).click();


test('a viewBox-only flag has a contrasting background in a quiz and when zoomed', async ({ page }) => {
  const flagUrl = '/norway-flag.svg';
  let starts = 0;
  await page.route(`**${flagUrl}`, route => route.fulfill({
    contentType: 'image/svg+xml',
    body: '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 22 16"><rect width="22" height="16" fill="white"/><rect y="5" width="22" height="11" fill="red"/></svg>'
  }));
  await page.route('**/api/saved-quizzes', route => route.fulfill({ json: [
    { domain: 'Countries', quizzes: [{ name: 'Flags', className: 'Country', mode: 'ABCD' }] }
  ] }));
  await page.route('**/api/quiz-setup', route => route.fulfill({ json: { formats: [{ mode: 'ABCD', label: 'ABCD' }] } }));
  await page.route('**/api/saved-quizzes/play?**', route => ++starts === 1
    ? route.fulfill({ status: 503, json: { error: 'Could not open Flags.' } })
    : route.fulfill({ json: { ask: 'Country', classAnswer: true, questions: [{
    prompts: [{ name: 'currentFlag', kind: 'image', url: flagUrl }],
    options: ['Svalbard and Jan Mayen', 'Denmark'],
    answer: 'Svalbard and Jan Mayen'
  }] } }));

  await page.goto('/play');
  await openDomain(page, 'Countries');
  await page.getByRole('button', { name: 'Play Flags', exact: true }).click();
  await expect(page.getByRole('alert')).toHaveText('Could not open Flags.');
  await expect(page.getByRole('button', { name: 'Choose another quiz' })).toBeVisible();
  await page.getByRole('button', { name: 'Retry' }).click();
  await expect(page.getByText('Which Country?', { exact: true })).toBeVisible();
  const zoom = page.getByRole('button', { name: 'Zoom image' });
  const image = zoom.locator('img');
  await expect(image).toHaveJSProperty('complete', true);
  await expect(image).toBeVisible();
  await expect(image).toHaveCSS('background-color', 'rgb(203, 213, 225)');
  await expect(image).toHaveCSS('box-shadow', 'rgb(203, 213, 225) 0px 0px 0px 4px');
  await zoom.click();
  const fullImage = page.locator('.overlay img');
  await expect(fullImage).toBeVisible();
  await expect(fullImage).toHaveCSS('background-color', 'rgb(203, 213, 225)');
});

test('a quiz image carousel can move past a failed download', async ({ page }) => {
  const missing = '/unavailable-flag.svg';
  const available = '/available-flag.svg';
  await page.route(`**${missing}`, route => route.fulfill({ status: 502 }));
  await page.route(`**${available}`, route => route.fulfill({
    contentType: 'image/svg+xml',
    body: '<svg xmlns="http://www.w3.org/2000/svg" width="22" height="16"><rect width="22" height="16" fill="red"/></svg>'
  }));
  await page.route('**/api/saved-quizzes', route => route.fulfill({ json: [
    { domain: 'Countries', quizzes: [{ name: 'Flags', className: 'Country', mode: 'ABCD' }] }
  ] }));
  await page.route('**/api/quiz-setup', route => route.fulfill({ json: { formats: [{ mode: 'ABCD', label: 'ABCD' }] } }));
  await page.route('**/api/saved-quizzes/play?**', route => route.fulfill({ json: { questions: [{
    prompts: [{ name: 'Flags', kind: 'images', values: [missing, available] }],
    options: ['First choice', 'Second choice'],
    answer: 'First choice'
  }] } }));

  await page.goto('/play');
  await openDomain(page, 'Countries');
  await page.getByRole('button', { name: 'Play Flags', exact: true }).click();
  await expect(page.getByText('Which one is this?', { exact: true })).toBeVisible();
  const status = page.getByText('Couldn’t load image', { exact: true });
  await expect(status).toBeVisible();
  await expect(page.getByRole('alert')).toContainText('Couldn’t load the prompt image for Flags.');
  await page.getByRole('button', { name: 'Keep question' }).click();
  await page.getByRole('button', { name: 'next', exact: true }).click();
  await expect(status).toHaveCount(0);
  await expect(page.locator(`img[src="${available}"]`)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Zoom image' })).toBeVisible();
});

test('Play groups saved quizzes by domain and type, and deletes only the confirmed quiz', async ({ page }) => {
  const firstQuiz = { name: 'Flags & places', className: 'Country', mode: 'ABCD' };
  const otherQuiz = { name: 'Languages', className: 'Country', mode: 'LIST' };
  let catalogue = [
    { domain: 'Other Countries', quizzes: [firstQuiz] },
    { domain: 'Countries', quizzes: [otherQuiz, firstQuiz] }
  ];
  let deletes = 0;
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/quiz-setup': return route.fulfill({ json: { formats: [
        { mode: 'ABCD', label: 'ABCD' }, { mode: 'LIST', label: 'List' }
      ] } });
      case '/api/saved-quizzes': return route.fulfill({ json: catalogue });
      case '/api/saved-quizzes/delete': {
        deletes++;
        expect(route.request().method()).toBe('DELETE');
        expect(url.searchParams.get('domain')).toBe('Countries');
        expect(url.searchParams.get('name')).toBe(firstQuiz.name);
        if (route.request().headers().authorization !== 'Basic ' + Buffer.from('builder:editor').toString('base64')) {
          return route.fulfill({ status: 401, headers: { 'WWW-Authenticate': 'Basic realm="modelbuilder"' } });
        }
        catalogue = [catalogue[0], { domain: 'Countries', quizzes: [otherQuiz] }];
        return route.fulfill({ json: { deleted: true } });
      }
      default: return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/play');
  await expect(page.getByRole('heading', { level: 2 })).toHaveText(['▸ Countries (2)', '▸ Other Countries (1)']);
  const countries = page.getByRole('region', { name: 'Countries', exact: true });
  const other = page.getByRole('region', { name: 'Other Countries', exact: true });
  const abcd = countries.getByRole('region', { name: 'ABCD' });
  const remove = abcd.getByRole('button', { name: 'Delete Flags & places' });
  // Domains start folded; opening one shows only its quizzes, and a second click folds it again.
  const countriesToggle = page.getByRole('button', { name: 'Countries (2)', exact: true });
  await expect(countriesToggle).toHaveAttribute('aria-expanded', 'false');
  await expect(page.getByRole('button', { name: /^Play / })).toHaveCount(0);
  await countriesToggle.click();
  await expect(countriesToggle).toHaveAttribute('aria-expanded', 'true');
  await expect(page.getByRole('button', { name: /^Play / })).toHaveCount(2);
  await countriesToggle.click();
  await expect(page.getByRole('button', { name: /^Play / })).toHaveCount(0);
  await openDomain(page, 'Countries');
  await openDomain(page, 'Other Countries');
  await expect(abcd.getByRole('button', { name: 'Play Flags & places', exact: true })).toBeVisible();
  await expect(countries.getByRole('region', { name: 'List' }).getByRole('button', { name: 'Play Languages', exact: true })).toBeVisible();
  await expect(other.getByRole('region', { name: 'ABCD' }).getByRole('button', { name: 'Play Flags & places', exact: true })).toBeVisible();

  await remove.click();
  const dialog = page.getByRole('dialog', { name: 'Delete “Flags & places”?' });
  await expect(dialog).toContainText('remove the saved quiz from Countries');
  await dialog.getByRole('button', { name: 'Cancel' }).click();
  await expect(dialog).toBeHidden();
  expect(deletes).toBe(0);

  await remove.click();
  const password = dialog.getByLabel('Editor password');
  const confirm = dialog.getByRole('button', { name: 'Delete quiz' });
  await password.fill('wrong');
  await confirm.click();
  await expect(dialog.getByRole('alert')).toContainText('Check the editor username and password.');
  await password.fill('editor');
  await confirm.click();
  await expect(dialog).toBeHidden();
  await expect(page.getByRole('status')).toHaveText('Deleted “Flags & places” from Countries.');
  await expect(abcd).toHaveCount(0);
  await expect(other.getByRole('button', { name: 'Play Flags & places', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { level: 2 })).toHaveText(['▾ Countries (1)', '▾ Other Countries (1)']);
  await page.reload();
  await openDomain(page, 'Countries');
  await expect(countries.getByRole('button', { name: 'Play Languages', exact: true })).toBeVisible();
  await expect(abcd).toHaveCount(0);
});

test('Configure checks and saves named quizzes and Play runs both formats by domain', async ({ page }) => {
  const saved = [];
  const formats = [
    { mode: 'ABCD', label: 'ABCD', defaultSize: 10, min: 1 },
    { mode: 'PAIRS', label: 'Pairing', defaultSize: 12, min: 2, max: 40 }
  ];
  const fields = [
    { name: 'symbol', label: 'Symbol', kind: 'text' },
    { name: 'name', label: 'Name', kind: 'text' },
    { name: 'empty', label: 'Empty', kind: 'text' },
    { name: 'mass', label: 'Atomic mass', kind: 'text' }
  ];
  const prompts = [{ name: 'Symbol', kind: 'text', value: 'He' }];
  const hint = { name: 'Atomic mass', kind: 'text', value: '4.0026' };
  await page.addInitScript(() => {
    const fetch = window.fetch;
    window.fetch = (input, options) => {
      if (String(input).endsWith('/api/quiz-setup/save')) {
        window.quizSaveCredentialsMode = options?.credentials;
      }
      return fetch(input, options);
    };
  });
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/quiz-setup':
        return route.fulfill({ json: { domains: [{ name: 'Periodic Table', types: ['Periodic Table:Element'] }], formats } });
      case '/api/fields':
        return route.fulfill({ json: fields });
      case '/api/groups':
        return route.fulfill({ json: null });
      case '/api/dimensions':
        return route.fulfill({ json: [] });
      case '/api/quiz-setup/save': {
        const credentials = route.request().headers().authorization;
        if (credentials === 'Basic ' + Buffer.from('builder:wrong').toString('base64')) {
          return route.fulfill({ status: 401, headers: { 'WWW-Authenticate': 'Basic realm="modelbuilder"' } });
        }
        expect(credentials).toBe('Basic ' + Buffer.from('builder:editor').toString('base64'));
        const { domain, quiz } = route.request().postDataJSON();
        expect(domain).toBe('Periodic Table');
        expect(quiz.className).toBe('Element');
        expect(quiz.queryFields).toEqual(['symbol']);
        if (quiz.answerFields.includes('empty')) {
          return route.fulfill({ status: 400, json: { error: 'These settings produce no playable items.' } });
        }
        expect(quiz.answerFields).toEqual(['name']);
        expect(quiz.hintField).toBe('mass');
        saved.push(quiz);
        return route.fulfill({ status: 201, json: { quiz, count: 2 } });
      }
      case '/api/saved-quizzes':
        return route.fulfill({ json: [{ domain: 'Periodic Table', quizzes: saved }] });
      case '/api/saved-quizzes/play': {
        expect(url.searchParams.get('domain')).toBe('Periodic Table');
        const quiz = saved.find((entry) => entry.name === url.searchParams.get('name'));
        if (quiz.mode === 'PAIRS') {
          return route.fulfill({ json: { ask: 'Name', pairs: [{ prompts, answer: 'Helium', hint }] } });
        }
        return route.fulfill({ json: { ask: 'Name', questions: [
          { prompts, options: ['Hydrogen', 'Helium'], answer: 'Helium', hint: { field: hint, example: true } }
        ] } });
      }
      default:
        return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/configure');
  await page.getByRole('textbox', { name: 'Quiz name' }).fill('Element names');
  const password = page.getByLabel('Editor password');
  await password.fill('wrong');
  const save = page.getByRole('button', { name: 'Check and save quiz' });
  await save.click();
  await expect(page.getByRole('alert')).toContainText('Check the editor username and password.');
  expect(await page.evaluate(() => window.quizSaveCredentialsMode)).toBe('omit');
  expect(saved).toHaveLength(0);
  await password.fill('editor');
  const answer = page.getByRole('checkbox', { name: 'Answer field Name' });
  const empty = page.getByRole('checkbox', { name: 'Answer field Empty' });
  await expect(answer).toBeChecked();
  await answer.uncheck();
  await empty.check();
  await save.click();
  await expect(page.getByRole('alert')).toHaveText('These settings produce no playable items.');
  expect(saved).toHaveLength(0);

  await empty.uncheck();
  await answer.check();
  await expect(page.getByRole('region', { name: 'Query fields' }).getByLabel('Query field Symbol')).toBeChecked();
  const answerSetup = page.getByRole('region', { name: 'Answer setup' });
  await expect(answerSetup.getByLabel('Answer field Name')).toBeChecked();
  await answerSetup.getByRole('button', { name: 'Hint', exact: true }).click();
  await expect(page.getByRole('checkbox', { name: 'Hint field Name' })).toHaveCount(0);
  await page.getByRole('checkbox', { name: 'Hint field Atomic mass' }).check();
  await save.click();
  await expect(page.getByRole('status')).toContainText('Saved “Element names” with 2 playable items.');
  await page.getByLabel('Quiz type').selectOption('PAIRS');
  await page.getByRole('textbox', { name: 'Quiz name' }).fill('Pair elements');
  await save.click();
  await expect(page.getByRole('status')).toContainText('Saved “Pair elements”');

  await page.getByRole('main').getByRole('link', { name: 'Play quizzes' }).click();
  await expect(page.getByRole('heading', { name: 'Periodic Table' })).toBeVisible();
  await expect(page.getByLabel('Quiz type')).toHaveCount(0);
  await openDomain(page, 'Periodic Table');
  await page.getByRole('button', { name: 'Play Element names', exact: true }).click();
  await expect(page.getByText('4.0026')).toHaveCount(0);
  await page.getByRole('button', { name: 'Hint', exact: true }).click();
  await expect(page.getByText('4.0026')).toBeVisible();
  await expect(page.getByText('Clue for one possible answer')).toBeVisible();
  await expect(page.getByRole('button', { name: 'See results' })).toHaveCount(0);
  await expect(page.getByText('Question 1 of 1 · Score 0')).toBeVisible();
  await page.getByRole('button', { name: 'Helium' }).click();
  await expect(page.getByText('Question 1 of 1 · Score 1')).toBeVisible();
  await page.getByRole('button', { name: 'See results' }).click();
  await page.getByRole('button', { name: 'Play again' }).click();
  await page.getByRole('button', { name: 'Show answer' }).click();
  await expect(page.getByRole('button', { name: 'Helium' })).toHaveClass(/correct/);
  await expect(page.getByText('Question 1 of 1 · Score 0')).toBeVisible();
  await page.getByRole('button', { name: 'See results' }).click();
  await page.getByRole('button', { name: 'Quit quiz' }).click();
  await page.getByRole('button', { name: 'Play Pair elements', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Hint', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'He', exact: true }).click();
  await page.getByRole('button', { name: 'Hint', exact: true }).click();
  await expect(page.getByText('4.0026')).toBeVisible();
  await page.getByRole('button', { name: 'Helium' }).click();
  await expect(page.getByText('Round 1 of 1 · Matched 1')).toBeVisible();
  await page.getByRole('button', { name: 'See results' }).click();
  await page.getByRole('button', { name: 'Play again' }).click();
  await page.getByRole('button', { name: 'Show answer' }).click();
  await expect(page.getByText('Pair 1', { exact: true })).toHaveCount(2);
  await expect(page.getByText('Round 1 of 1 · Matched 0')).toBeVisible();
  await page.getByRole('button', { name: 'See results' }).click();
});

test('Configure follows the browsing selection and saves List and Categorize', async ({ page }) => {
  const saved = [];
  const domains = [
    { name: 'Countries', types: ['Countries:Country'] },
    { name: 'Mythology', types: ['Mythology:Work', 'Mythology:Character'] }
  ];
  const formats = [
    ['ABCD', 'ABCD'], ['LIST', 'List'], ['PAIRS', 'Pairing'], ['CATEGORIZE', 'Categorize'],
    ['SIX_DEGREES', 'Six Degrees'], ['CONNECTIVITY', 'Connected? (Yes/No)']
  ].map(([mode, label]) => ({ mode, label, defaultSize: 10, min: 1, ...(mode === 'ABCD' ? {} : { max: 50 }) }));
  const group = 'All Character/Kind';
  const fields = [
    { name: 'story', label: 'Story', expandable: true, kind: 'ref' },
    { name: 'name', label: 'Name', kind: 'text' },
    { name: 'kind', label: 'Kind', kind: 'text' },
    { name: 'clue', label: 'Clue', kind: 'text' }
  ];
  const prompts = [{ name: 'Story', kind: 'text', value: 'A traveler returns home' }];

  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/domains': return route.fulfill({ json: domains });
      case '/api/quiz-setup': return route.fulfill({ json: { domains, formats } });
      case '/api/viewables': case '/api/dimensions': return route.fulfill({ json: [] });
      case '/api/fields':
        return route.fulfill({ json: url.searchParams.get('path') === 'story'
          ? [{ name: 'opening', label: 'Opening', kind: 'text' }] : fields });
      case '/api/groups':
        return route.fulfill({ json: {
          name: 'All Character', fullName: 'All Character', count: 4, children: [
            { name: 'Kind', fullName: group, count: 4, role: 'FACET', canCategorize: true, categoryField: 'kind',
              children: [{ name: 'Mortals', fullName: `${group}/Mortals` }, { name: 'Deities', fullName: `${group}/Deities` }] }
          ]
        } });
      case '/api/quiz-setup/save': {
        const { quiz, domain } = route.request().postDataJSON();
        expect(domain).toBe('Mythology');
        expect(quiz.className).toBe('Character');
        expect(quiz.queryFields).toEqual(['story.opening']);
        if (quiz.mode === 'CATEGORIZE') {
          expect(quiz.group).toBe(group);
          expect(quiz.answerFields).toBeUndefined();
        } else {
          expect(quiz.answerFields).toEqual(['name']);
          expect(quiz.hideQueryLinks).toBe(true);
          expect(quiz.hideAnswerLinks).toBe(true);
        }
        saved.push(quiz);
        return route.fulfill({ status: 201, json: { quiz, count: 1 } });
      }
      case '/api/saved-quizzes': return route.fulfill({ json: [{ domain: 'Mythology', quizzes: saved }] });
      case '/api/saved-quizzes/play': {
        const list = url.searchParams.get('name') === 'Characters in a list';
        const [correct, other] = list ? ['Odysseus', 'Athena'] : ['Mortals', 'Deities'];
        return route.fulfill({ json: {
          ask: list ? 'name' : 'category',
          choices: [correct, other].map((value) => ({ value, label: value })),
          questions: [{ prompts, answer: correct, correctAnswers: [correct] }]
        } });
      }
      default: return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/');
  await page.getByLabel('Domain').selectOption('Mythology');
  await page.getByLabel('Class').selectOption('Mythology:Character');
  await page.getByRole('link', { name: 'Configure quiz' }).click();
  await expect(page.getByLabel('Domain')).toHaveValue('Mythology');
  await expect(page.getByLabel('Class')).toHaveValue('Mythology:Character');
  await expect(page.getByLabel('Quiz type').locator('option')).toHaveText(formats.map(({ label }) => label));
  const query = page.getByRole('region', { name: 'Query fields' });
  const answers = page.getByRole('region', { name: 'Answer setup' });
  await page.getByLabel('Quiz type').selectOption('LIST');
  await query.getByLabel('Query field Story', { exact: true }).uncheck();
  await query.getByRole('button', { name: 'Expand Story' }).click();
  await query.getByLabel('Query field Opening').check();
  await expect(answers.getByLabel('Answer field Opening')).toHaveCount(0);
  await query.getByLabel('Hide links to instances').check();
  await answers.getByLabel('Hide links to instances').check();
  await page.getByLabel('Editor password').fill('editor');
  await page.getByLabel('Quiz name').fill('Characters in a list');
  const save = page.getByRole('button', { name: 'Check and save quiz' });
  await save.click();
  await expect(page.getByRole('status')).toContainText('Saved “Characters in a list”');

  await page.getByLabel('Quiz type').selectOption('CATEGORIZE');
  await expect(save).toBeDisabled();
  await page.getByRole('button', { name: 'Kind 4' }).click();
  await expect(query.getByLabel('Query field Kind')).toHaveCount(0);
  await expect(answers.getByText('The selected group’s immediate subgroups supply the answers.')).toBeVisible();
  await page.getByLabel('Quiz name').fill('Categorize characters');
  await save.click();
  await expect(page.getByRole('status')).toContainText('Saved “Categorize characters”');

  await page.getByRole('main').getByRole('link', { name: 'Play quizzes' }).click();
  await openDomain(page, 'Mythology');
  await page.getByRole('button', { name: 'Play Characters in a list', exact: true }).click();
  const search = page.getByRole('searchbox', { name: 'Search answers' });
  await search.fill('Athena');
  await expect(page.getByRole('button', { name: 'Odysseus', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Athena', exact: true }).click();
  await expect(page.getByRole('status')).toContainText('Try another answer.');
  await page.getByRole('button', { name: 'Show answer' }).click();
  await expect(page.getByRole('button', { name: /Odysseus.*Answer/ })).toHaveClass(/correct/);
  await page.getByRole('button', { name: 'Quit quiz' }).click();
  await page.getByRole('button', { name: 'Play Categorize characters', exact: true }).click();
  await expect(page.getByText('Which category?')).toBeVisible();
  await page.getByRole('button', { name: 'Mortals', exact: true }).click();
  await expect(page.getByText('Question 1 of 1 · Score 1')).toBeVisible();
});

for (const [mode, label, moveMode = 'FREE'] of [
  ['SIX_DEGREES', 'Six Degrees'], ['SIX_DEGREES', 'Six Degrees ABCD', 'ABCD'],
  ['SIX_DEGREES', 'Six Degrees List', 'LIST'], ['CONNECTIVITY', 'Connected? (Yes/No)']
]) {
  test(`${label} saves connection fields and reveals the path in Play`, async ({ page }) => {
    let saved;
    const title = 'Family connections';
    const yesNo = mode === 'CONNECTIVITY';
    const guided = moveMode !== 'FREE';
    const position = (status, stepsRemaining, ...labels) => ({
      status, stepsRemaining, choices: labels.map(label => ({ label, key: label.toLowerCase() }))
    });
    const sharedField = yesNo ? 'languageUses.language' : 'language';
    const sharedLabel = yesNo ? 'Language uses → Language' : 'language';
    const display = (value) => ({ name: '@view:display', heading: 'Display label', kind: 'text', value });
    const steps = [
      { from: 'A', to: 'B', fromNode: 'a', toNode: 'b', relationship: 'father', forward: true,
        additionalReasons: [{ relationship: 'Shared language (Greek)', undirected: true }] },
      { from: 'B', to: 'C', fromNode: 'b', toNode: 'c', relationship: 'Shared language (Latin)', undirected: true }
    ];
    await page.route('**/api/**', async (route) => {
      switch (new URL(route.request().url()).pathname) {
        case '/api/quiz-setup':
          return route.fulfill({ json: {
            domains: [{ name: 'Mythology', types: ['Mythology:Character'] }],
            formats: [{ mode: 'SIX_DEGREES', label: 'Six Degrees', defaultSize: 10, min: 1, max: 50 },
              { mode: 'CONNECTIVITY', label: 'Connected? (Yes/No)', defaultSize: 10, min: 1, max: 50 }],
            sixDegreesMoveModes: [{ mode: 'FREE', label: 'Type a card' }, { mode: 'ABCD', label: 'ABCD' },
              { mode: 'LIST', label: 'List' }]
          } });
        case '/api/fields':
          return route.fulfill({ json: [
            { name: '@view:display', label: 'Display label', kind: 'text', connection: false },
            { name: 'father', label: 'father', kind: 'refs', connection: true },
            { name: 'mother', label: 'mother', kind: 'refs', connection: true },
            { name: 'language', label: 'language', kind: 'list', sharedValueConnection: true },
            { name: 'languageUses', label: 'Language uses', kind: 'refs', nestedConnections: [
              { name: 'languageUses.language', label: 'Language uses → Language', sharedValueConnection: true }
            ] },
            { name: 'kind', label: 'Character type', kind: 'text' }
          ] });
        case '/api/groups':
          return route.fulfill({ json: null });
        case '/api/dimensions':
          return route.fulfill({ json: [] });
        case '/api/quiz-setup/save':
          saved = route.request().postDataJSON().quiz;
          expect(saved.mode).toBe(mode);
          expect(saved.moveMode).toBe(guided ? moveMode : undefined);
          expect(saved.connectionFields).toEqual(['father', 'mother']);
          expect(saved.sharedValueFields).toEqual([sharedField]);
          expect(saved.queryFields).toEqual(['@view:display']);
          expect(saved.hintField).toBe('kind');
          return route.fulfill({ status: 201, json: { quiz: saved, count: yesNo ? 2 : 1 } });
        case '/api/saved-quizzes':
          return route.fulfill({ json: saved ? [{ domain: 'Mythology', quizzes: [saved] }] : [] });
        case '/api/saved-quizzes/play': {
          const rounds = [{ start: [display('A')], end: [display('C')], startNode: 'a', endNode: 'c', steps,
            ...(guided ? { position: position('PLAYING', 2, 'B', 'D', 'E', 'F') } : {}),
            startHint: { name: 'Character type', kind: 'text', value: 'Mortal' },
            endHint: { name: 'Character type', kind: 'text', value: 'Deity' } }];
          if (yesNo) rounds.push({ start: [display('A')], end: [display('D')], steps: [] });
          return route.fulfill({ json: { rounds, nodeChoices: yesNo || guided ? [] :
            ['A', 'B', 'C', 'D'].map((label) => ({ label, key: label.toLowerCase() })) } });
        }
        case '/api/saved-quizzes/next-node': {
          expect(yesNo).toBe(false);
          const request = route.request().postDataJSON();
          expect(request.name).toBe(title);
          expect(request.endNode).toBe('c');
          if (request.guess === 'd') {
            expect(request.path).toEqual(['a']);
            return route.fulfill({ json: { position: position('DEAD_END', null), step: {
              from: 'A', to: 'D', fromNode: 'a', toNode: 'd', relationship: 'mother', forward: true
            } } });
          }
          if (moveMode === 'ABCD' && request.guess === 'e') {
            expect(request.path).toEqual(['a', 'b']);
            return route.fulfill({ json: { step: null, position: position('PLAYING', 1, 'C', 'E', 'F', 'G') } });
          }
          if (request.guess === 'e') {
            expect(request.path).toEqual(['a']);
            return route.fulfill({ json: { position: position('PLAYING', 2, 'G'), step: {
              from: 'A', to: 'E', fromNode: 'a', toNode: 'e', relationship: 'mother', forward: true
            } } });
          }
          if (request.guess === 'g') {
            expect(request.path).toEqual(['a', 'e']);
            return route.fulfill({ json: { position: position('PLAYING', 1, 'C'), step: {
              from: 'E', to: 'G', fromNode: 'e', toNode: 'g', relationship: 'father', forward: true
            } } });
          }
          if (request.path.at(-1) === 'g') {
            expect(request.guess).toBe('c');
            return route.fulfill({ json: { position: position('COMPLETE', 0), step: {
              from: 'G', to: 'C', fromNode: 'g', toNode: 'c', relationship: 'father', forward: true
            } } });
          }
          if (request.guess === null) {
            expect(request.path).toEqual(['a']);
            return route.fulfill({ json: { step: steps[0],
              position: position('PLAYING', 1, ...(moveMode === 'ABCD' ? ['C', 'E', 'F', 'G'] : ['C'])) } });
          }
          expect(request.path).toEqual(['a', 'b']);
          expect(request.guess).toBe('c');
          return route.fulfill({ json: { step: steps[1], position: position('COMPLETE', 0), shortest: true } });
        }
        default:
          return route.fulfill({ status: 404 });
      }
    });

    await page.goto('/configure');
    await page.getByRole('textbox', { name: 'Quiz name' }).fill(title);
    await page.getByLabel('Editor password').fill('editor');
    await page.getByLabel('Quiz type').selectOption(mode);
    if (guided) await page.getByLabel('Move selection').selectOption(moveMode);
    await expect(page.getByRole('checkbox', { name: 'Card field Display label' })).toBeChecked();
    await expect(page.getByRole('combobox', { name: 'Connection rule for Display label' })).toHaveCount(0);
    await page.getByRole('checkbox', { name: 'Card field father' }).check();
    await page.getByRole('combobox', { name: 'Connection rule for father' }).selectOption({ label: 'Direct link' });
    await expect(page.getByRole('checkbox', { name: 'Card field father' })).toHaveCount(0);
    await page.getByRole('combobox', { name: 'Connection rule for mother' }).selectOption({ label: 'Direct link' });
    await page.getByRole('combobox', { name: `Connection rule for ${sharedLabel}`, exact: true })
      .selectOption({ label: 'Shared value' });
    await page.getByRole('button', { name: 'Hint', exact: true }).click();
    await expect(page.getByRole('checkbox', { name: 'Hint field father' })).toHaveCount(0);
    await page.getByRole('checkbox', { name: 'Hint field Character type' }).check();
    await page.getByRole('button', { name: 'Check and save quiz' }).click();
    await page.getByRole('main').getByRole('link', { name: 'Play quizzes' }).click();
    await openDomain(page, 'Mythology');
    const savedQuiz = page.getByRole('button', { name: 'Play Family connections', exact: true });
    await savedQuiz.click();
    const rules = page.getByRole('region', { name: 'Connection fields' });
    await expect(rules.locator('dt')).toHaveText(['father', 'mother', sharedLabel]);
    await expect(rules.locator('dd')).toHaveText(['Direct link', 'Direct link', 'Shared value']);
    await page.getByRole('button', { name: 'Quit quiz' }).click();
    await expect(rules).toHaveCount(0);
    await savedQuiz.click();
    const path = page.getByRole('list', { name: yesNo ? 'Revealed path' : 'Your path' });
    await expect(page.getByText('Display label', { exact: true })).toHaveCount(2);
    await expect(page.getByText('@view:display', { exact: true })).toHaveCount(0);
    await expect(path).toHaveCount(0);
    await expect(page.getByText('Mortal')).toHaveCount(0);
    await page.getByRole('button', { name: 'Hint', exact: true }).click();
    await expect(page.getByText('Mortal')).toBeVisible();
    await expect(page.getByText('Deity')).toBeVisible();
    await expect(path).toHaveCount(0);
    if (yesNo) {
      await expect(page.getByRole('heading', { name: 'Are these two connected?' })).toBeVisible();
      await expect(page.getByLabel('Next node', { exact: true })).toHaveCount(0);
      await page.getByRole('button', { name: 'Yes', exact: true }).click();
      await expect(page.getByRole('status')).toContainText('Correct.');
      await expect(path.getByRole('listitem')).toHaveCount(2);
      await expect(path.getByRole('listitem').first()).toContainText('A — Shared language (Greek) — B');
      await expect(path.getByRole('listitem').last()).toHaveText('B — Shared language (Latin) — C');
      await page.getByRole('button', { name: 'Next round' }).click();
      await expect(path).toHaveCount(0);
      await page.getByRole('button', { name: 'Show answer' }).click();
      await expect(page.getByRole('status')).toContainText('There is no path between them in the loaded data.');
      await expect(page.getByRole('status')).not.toContainText('Correct.');
      await expect(path).toHaveCount(0);
    } else {
      const next = page.getByLabel('Next node', { exact: true });
      const progress = page.getByText(/Shortest from start: 2 steps/);
      await expect(progress).toContainText('Steps taken: 0');
      if (moveMode === 'ABCD') {
        const options = page.getByRole('group', { name: 'Next move choices' });
        await expect(options.getByRole('button')).toHaveCount(4);
        await options.getByRole('button', { name: 'B. D', exact: true }).click();
      } else if (moveMode === 'LIST') {
        await page.getByLabel('Find a connected card').fill('d');
        const options = page.getByRole('list', { name: 'Connected cards' });
        await expect(options.getByRole('button')).toHaveCount(1);
        await options.getByRole('button', { name: 'D', exact: true }).click();
      } else {
        await next.fill('D');
        await next.press('Enter');
      }
      await expect(path.getByRole('listitem')).toHaveText('A → mother → D');
      await expect(page.getByRole('status')).toContainText('Dead end');
      await expect(page.getByRole('button', { name: 'Reveal next node' })).toBeDisabled();
      await expect(page.getByRole('button', { name: 'Show solution' })).toBeEnabled();
      await expect(path.getByRole('listitem')).toHaveCount(1);
      await page.getByRole('button', { name: 'Undo last move' }).click();
      await expect(path).toHaveCount(0);
      if (moveMode === 'LIST') {
        await page.getByRole('button', { name: 'E', exact: true }).click();
        await expect(progress).toContainText('Shortest from here: 2');
        await expect(progress).toContainText('At least 1 extra step');
        await page.getByRole('button', { name: 'G', exact: true }).click();
        await page.getByRole('button', { name: 'C', exact: true }).click();
        await expect(progress).toHaveText('Shortest from start: 2 steps · Steps taken: 3 · 1 extra step');
        const undo = page.getByRole('button', { name: 'Undo last move' });
        for (let i = 0; i < 3; i++) await undo.click();
        await expect(progress).toContainText('Steps taken: 0');
        await expect(progress).not.toContainText('extra step');
      }
      await page.getByRole('button', { name: 'Reveal next node' }).click();
      await expect(progress).toContainText('Shortest from here: 1');
      await expect(path.getByRole('listitem')).toHaveCount(1);
      await expect(path.getByRole('listitem').first()).toContainText('A → father → B');
      await expect(path.getByRole('listitem').first()).toContainText('A — Shared language (Greek) — B');
      if (moveMode === 'ABCD') {
        const options = page.getByRole('group', { name: 'Next move choices' });
        await expect(options.getByRole('button')).toHaveCount(4);
        await options.getByRole('button', { name: 'B. E', exact: true }).click();
        await expect(page.getByRole('status')).toHaveText('That card is not connected to the current card.');
        await expect(path.getByRole('listitem')).toHaveCount(1);
        await options.getByRole('button', { name: 'A. C', exact: true }).click();
      }
      else if (moveMode === 'LIST') await page.getByRole('button', { name: 'C', exact: true }).click();
      else {
        await next.fill('C');
        await page.getByRole('button', { name: 'Add node' }).click();
      }
      await expect(page.getByRole('status')).toHaveText('Path complete.');
      await expect(progress).toContainText('Steps taken: 2');
      await expect(path.getByRole('listitem').last()).toHaveText('B — Shared language (Latin) — C');
      await page.getByRole('button', { name: 'Undo last move' }).click();
      await page.getByRole('button', { name: 'Show solution' }).click();
      await expect(path.getByRole('listitem')).toHaveCount(2);
      await expect(path.getByRole('listitem').last()).toHaveText('B — Shared language (Latin) — C');
      await expect(page.getByRole('button', { name: 'Reveal next node' })).toBeDisabled();
    }
    await page.getByRole('button', { name: 'Finish' }).click();
    await expect(page.getByText('All rounds complete.')).toBeVisible();
  });
}

test('editing and trying an ABCD quiz above 50 preserves the draft and handles clue errors', async ({ page }) => {
  const original = {
    name: 'Element symbols', description: 'First description', className: 'Element',
    mode: 'ABCD', size: 2, group: '', queryFields: ['symbol'], answerFields: ['name']
  };
  let saved = original;
  let trialRequests = 0;
  let saves = 0;
  let imageRequests = 0;
  const clueUrl = '/trial-symbol.svg';
  const unavailableUrl = '/missing-trial-clue.svg';
  await page.route(`**${clueUrl}`, route => ++imageRequests === 1
    ? route.fulfill({ status: 503 })
    : route.fulfill({ contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="60" height="40"><text x="0" y="20">He</text></svg>' }));
  await page.route(`**${unavailableUrl}`, route => route.fulfill({ status: 503 }));
  await page.route('**/api/**', route => {
    switch (new URL(route.request().url()).pathname) {
      case '/api/quiz-setup':
        return route.fulfill({ json: {
          domains: [{ name: 'Periodic Table', types: ['Periodic Table:Element'] }],
          formats: [{ mode: 'ABCD', label: 'ABCD', defaultSize: 10, min: 1 }]
        } });
      case '/api/fields':
        return route.fulfill({ json: [
          { name: 'symbol', label: 'Symbol', kind: 'text' },
          { name: 'name', label: 'Name', kind: 'text' }
        ] });
      case '/api/groups': return route.fulfill({ json: null });
      case '/api/dimensions': return route.fulfill({ json: [] });
      case '/api/saved-quizzes':
        return route.fulfill({ json: [{ domain: 'Periodic Table', quizzes: [saved] }] });
      case '/api/quiz-setup/try': {
        expect(route.request().postDataJSON()).toEqual({
          domain: 'Periodic Table',
          quiz: { ...original, name: 'Identify elements', description: 'Draft description', size: 75 }
        });
        expect(route.request().headers().authorization).toBeUndefined();
        if (++trialRequests === 1) {
          return route.fulfill({ status: 503, json: { error: 'Could not start the trial.' } });
        }
        return route.fulfill({ json: { game: { ask: 'Name', questions: [
          { prompts: [{ name: 'symbol', kind: 'image', url: unavailableUrl }],
            options: ['Hydrogen', 'Helium'], answer: 'Hydrogen' },
          { prompts: [{ name: 'symbol', kind: 'image', url: clueUrl }],
            options: ['Hydrogen', 'Helium'], answer: 'Helium' }
        ] } } });
      }
      case '/api/quiz-setup/save': {
        const { original: previous, quiz } = route.request().postDataJSON();
        expect(previous).toEqual(original);
        expect(route.request().headers().authorization).toBe('Basic ' + Buffer.from('builder:editor').toString('base64'));
        saves++;
        saved = quiz;
        return route.fulfill({ status: 200, json: { quiz, count: 2 } });
      }
      default: return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/configure');
  const picker = page.getByRole('combobox', { name: 'Saved quiz', exact: true });
  const name = page.getByLabel('Quiz name', { exact: true });
  const description = page.getByLabel('Description', { exact: true });
  await picker.selectOption(original.name);
  await expect(description).toHaveValue(original.description);
  const questions = page.getByLabel('Questions', { exact: true });
  await expect(questions).toHaveValue('2');
  await expect(questions).not.toHaveAttribute('max', /.+/);
  await questions.fill('75');
  await name.fill('Identify elements');
  await description.fill('Draft description');
  await page.getByRole('button', { name: 'Try quiz', exact: true }).click();
  await expect(page.getByRole('alert')).toHaveText('Could not start the trial.');
  await expect(page.getByRole('button', { name: 'Edit settings' })).toBeVisible();
  await page.getByRole('button', { name: 'Retry', exact: true }).click();

  const trial = page.getByRole('dialog', { name: 'Try quiz' });
  await expect(trial.getByText('Draft description')).toBeVisible();
  await expect(trial.getByRole('alert')).toContainText('Couldn’t load the prompt image');
  await expect(trial.getByText('Question 1 of 2', { exact: false })).toBeVisible();
  await expect(trial.getByRole('button', { name: 'Hydrogen', exact: true })).toBeDisabled();
  await expect(trial.getByRole('button', { name: 'Keep question' })).toBeVisible();
  await expect(trial.getByRole('button', { name: 'End quiz' })).toBeVisible();
  await trial.getByRole('button', { name: 'Skip question' }).click();
  await expect(trial.getByText('Question 2 of 2', { exact: false })).toBeVisible();
  await expect(trial.getByRole('alert')).toContainText('Couldn’t load the prompt image');
  await trial.getByRole('button', { name: 'Retry', exact: true }).click();
  await expect(trial.locator(`img[src="${clueUrl}"]`)).toHaveJSProperty('naturalWidth', 60);
  await trial.getByRole('button', { name: 'Helium', exact: true }).click();
  await trial.getByRole('button', { name: 'Finish trial' }).click();

  await expect(trial).toBeHidden();
  await expect(page.getByText('Trial complete. Score 1 of 1.')).toBeVisible();
  await expect(picker).toHaveValue(original.name);
  await expect(name).toHaveValue('Identify elements');
  await expect(description).toHaveValue('Draft description');
  await page.getByRole('button', { name: 'Try quiz', exact: true }).click();
  await trial.getByRole('button', { name: 'Quit quiz' }).click();
  await expect(trial).toBeHidden();
  await expect(picker).toHaveValue(original.name);
  await expect(description).toHaveValue('Draft description');
  expect(saves).toBe(0);
  await page.getByLabel('Editor password').fill('editor');
  await page.getByRole('button', { name: 'Check and save changes' }).click();
  await expect(picker).toHaveValue('Identify elements');
  expect(saves).toBe(1);
  await page.reload();
  await picker.selectOption('Identify elements');
  await expect(description).toHaveValue('Draft description');
  await expect(questions).toHaveValue('75');
});

test('Configure saves and reopens Top N independently of question and work-image counts', async ({ page }) => {
  let saved = {
    name: 'Identify the painter', className: 'Painter', mode: 'LIST', size: 5, group: '',
    queryFields: ['works.image'], answerFields: ['@view:display']
  };
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url());
    switch (url.pathname) {
      case '/api/quiz-setup': return route.fulfill({ json: {
        domains: [{ name: 'Painting', types: ['Painting:Painter'] }],
        formats: [{ mode: 'LIST', label: 'List', defaultSize: 10, min: 1, max: 50 }]
      } });
      case '/api/fields':
        return route.fulfill({ json: url.searchParams.get('path') === 'works'
          ? [{ name: 'image', label: 'Image', kind: 'image', collection: true }]
          : [{ name: 'works', label: 'Works', kind: 'refs', expandable: true, collection: true },
            { name: 'sitelinkCount', label: 'sitelinkCount', kind: 'text',
              sortFields: [{ field: 'sitelinkCount', label: 'sitelinkCount' }] },
            { name: '@view:display', label: 'Painter name', kind: 'text' }] });
      case '/api/groups': return route.fulfill({ json: null });
      case '/api/dimensions': return route.fulfill({ json: [] });
      case '/api/saved-quizzes': return route.fulfill({ json: [{ domain: 'Painting', quizzes: [saved] }] });
      case '/api/quiz-setup/save': {
        const { original, quiz } = route.request().postDataJSON();
        expect(original).toEqual(saved);
        expect(quiz.queryFields).toEqual(['works.image']);
        expect(quiz.promptLimits).toEqual({ 'works.image': 1 });
        expect(quiz.topN).toEqual({ sort: [{ field: 'sitelinkCount', direction: 'DESCENDING' }], limit: 100 });
        expect(quiz.size).toBe(5);
        saved = quiz;
        return route.fulfill({ json: { quiz, count: 5 } });
      }
      default: return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/configure');
  const picker = page.getByRole('combobox', { name: 'Saved quiz', exact: true });
  const query = page.getByRole('region', { name: 'Query fields' });
  await picker.selectOption(saved.name);
  // As in QuizApp, Works reads as ticked while a field inside it is selected.
  const works = query.getByRole('checkbox', { name: 'Query field Works' });
  await expect(works).toBeChecked();
  await query.getByRole('button', { name: 'Expand Works' }).click();
  const image = query.getByRole('checkbox', { name: 'Query field Image' });
  await expect(image).toBeChecked();
  // Unticking the owner clears its branch; ticking it with nothing inside selects its caption,
  // and a nested tick then replaces that caption-only choice.
  await works.uncheck();
  await expect(image).not.toBeChecked();
  await works.check();
  await expect(image).not.toBeChecked();
  await image.check();
  await expect(works).toBeChecked();
  const limit = query.getByRole('spinbutton', { name: 'Max items for works.image' });
  await expect(limit).toHaveAttribute('placeholder', 'All');
  await expect(limit).toHaveValue('');
  await limit.fill('1');
  const ranking = page.getByRole('region', { name: 'Top N', exact: true });
  const rankingField = ranking.getByRole('checkbox', { name: 'Sort field sitelinkCount' });
  const rankingDirection = ranking.getByRole('combobox', { name: 'Direction for sitelinkCount' });
  const topN = ranking.getByRole('spinbutton', { name: 'Top N', exact: true });
  const rankingDisclosure = ranking.getByText('Top N sort', { exact: true });
  await ranking.getByRole('checkbox', { name: 'Limit to Top N' }).check();
  await rankingDisclosure.click();
  await rankingField.check();
  await expect(rankingDirection).toHaveValue('DESCENDING');
  await topN.fill('100');
  await page.getByLabel('Editor password').fill('editor');
  await page.getByRole('button', { name: 'Check and save changes' }).click();
  await expect.poll(() => saved.promptLimits?.['works.image']).toBe(1);
  await page.reload();
  await picker.selectOption(saved.name);
  await expect(works).toBeChecked();
  await query.getByRole('button', { name: 'Expand Works' }).click();
  await expect(limit).toHaveValue('1');
  await rankingDisclosure.click();
  await expect(rankingField).toBeChecked();
  await expect(rankingDirection).toHaveValue('DESCENDING');
  await expect(topN).toHaveValue('100');
  await expect(page.getByLabel('Questions', { exact: true })).toHaveValue('5');

  // Modify in Play opens the same saved quiz in Configure, as the Saved quiz menu does.
  await page.goto('/play');
  await openDomain(page, 'Painting');
  await page.getByRole('button', { name: `Modify ${saved.name}`, exact: true }).click();
  await expect(page).toHaveURL(/\/configure\?domain=Painting&quiz=Identify\+the\+painter$/);
  await expect(picker).toHaveValue(saved.name);
  await expect(page.getByLabel('Quiz name')).toHaveValue(saved.name);
  await expect(works).toBeChecked();
  await rankingDisclosure.click();
  await expect(rankingField).toBeChecked();
  await expect(rankingDirection).toHaveValue('DESCENDING');
  await expect(topN).toHaveValue('100');

  await page.goto('/configure?domain=Painting&quiz=Gone');
  await expect(page.getByText('The saved quiz “Gone” is not available in Painting.')).toBeVisible();
  await expect(picker).toHaveValue('');
});

test('Ordering saves six painters per round and accepts either order for tied birth dates', async ({ page }) => {
  const sort = [{ field: 'dateOfBirth', direction: 'ASCENDING' }];
  const ordering = { sort, cardsPerRound: 6 };
  const card = (name, rank, date) => ({ id: name, rank, sortValues: [date],
    prompts: [{ name: '@view:display', kind: 'text', value: name }] });
  const round = [
    card('Painter C', 2, '1564-01-02'), card('Painter A', 1, '1452-04-15'),
    card('Painter B', 2, '1564-01-02'), card('Painter D', 3, '1571-09-29'),
    card('Painter E', 4, '1593-07-08'), card('Painter F', 5, '1606-07-15')
  ];
  const game = { sort: [{ label: 'Birth date', direction: 'ASCENDING' }], rounds: [round] };
  let saved;
  await page.route('**/api/**', route => {
    switch (new URL(route.request().url()).pathname) {
      case '/api/quiz-setup': return route.fulfill({ json: {
        domains: [{ name: 'Painting', types: ['Painting:Painter'] }],
        formats: [{ mode: 'ORDERING', label: 'Ordering', defaultSize: 10, min: 1 }]
      } });
      case '/api/fields': return route.fulfill({ json: [
        { name: '@view:display', label: 'Painter name', kind: 'text' },
        { name: 'dateOfBirth', label: 'Birth date', kind: 'text', sortFields: [{ field: 'dateOfBirth', label: 'Birth date' }] },
        { name: 'sitelinkCount', label: 'Sitelink count', kind: 'text',
          sortFields: [{ field: 'sitelinkCount', label: 'Sitelink count' }] }
      ] });
      case '/api/groups': return route.fulfill({ json: null });
      case '/api/dimensions': return route.fulfill({ json: [] });
      case '/api/saved-quizzes':
        return route.fulfill({ json: saved ? [{ domain: 'Painting', quizzes: [saved] }] : [] });
      case '/api/quiz-setup/try':
      case '/api/quiz-setup/save': {
        const { quiz } = route.request().postDataJSON();
        expect(quiz.mode).toBe('ORDERING');
        expect(quiz.ordering).toEqual(ordering);
        expect(quiz.queryFields).toEqual(['@view:display']);
        if (route.request().url().endsWith('/try')) {
          expect(quiz.topN).toBeUndefined();
          return route.fulfill({ json: { game } });
        }
        expect(quiz.topN).toEqual({ sort: [
          { field: 'sitelinkCount', direction: 'DESCENDING' },
          { field: 'dateOfBirth', direction: 'DESCENDING' }
        ], limit: 10 });
        saved = quiz;
        return route.fulfill({ json: { quiz, count: 1 } });
      }
      case '/api/saved-quizzes/play': return route.fulfill({ json: game });
      default: return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/configure');
  await page.getByLabel('Quiz name', { exact: true }).fill('Order painters');
  const ranking = page.getByRole('region', { name: 'Top N', exact: true });
  const orderingPanel = page.getByRole('region', { name: 'Ordering sort', exact: true });
  const orderingDisclosure = orderingPanel.getByText('Ordering sort', { exact: true });
  const rankingDisclosure = ranking.getByText('Top N sort', { exact: true });
  const sortField = orderingPanel.getByRole('checkbox', { name: 'Sort field Birth date' });
  const save = page.getByRole('button', { name: 'Check and save quiz', exact: true });
  await expect(sortField).toBeHidden();
  await expect(save).toBeDisabled();
  await expect(save).toHaveAccessibleDescription('Choose valid sort fields under Ordering sort.');
  await orderingDisclosure.click();
  await sortField.check();
  await page.getByLabel('Cards per round', { exact: true }).fill('6');
  await expect(save).toBeDisabled();
  await expect(save).toHaveAccessibleDescription('Enter the editor password.');
  await page.getByRole('button', { name: 'Try quiz' }).click();
  const trial = page.getByRole('dialog', { name: 'Try quiz' });
  const rows = trial.getByRole('list', { name: 'Card order' }).getByRole('listitem');
  await expect(rows).toHaveCount(6);
  await expect(trial.getByText('Birth date (ascending)')).toBeVisible();
  await expect(trial.getByText('1564-01-02')).toHaveCount(0);
  await trial.getByRole('button', { name: 'Move card 2 up' }).click();
  await expect(rows.nth(1)).toContainText('Painter C');
  await expect(rows.nth(2)).toContainText('Painter B');
  await trial.getByRole('button', { name: 'Check', exact: true }).click();
  await expect(trial.getByRole('status')).toHaveText('Correct.');
  await expect(trial.getByText('1564-01-02')).toHaveCount(2);
  await trial.getByRole('button', { name: 'Finish', exact: true }).click();
  await expect(trial).toBeHidden();
  await expect(sortField).toBeChecked();

  await ranking.getByRole('checkbox', { name: 'Limit to Top N' }).check();
  await expect(save).toHaveAccessibleDescription('Enter a whole number from 1 to 2,147,483,647 for Top N.');
  await ranking.getByRole('spinbutton', { name: 'Top N', exact: true }).fill('10');
  await expect(save).toHaveAccessibleDescription('Choose valid sort fields under Top N sort.');
  await rankingDisclosure.click();
  await expect(sortField).toBeHidden();
  await ranking.getByRole('checkbox', { name: 'Sort field Sitelink count' }).check();
  await ranking.getByRole('checkbox', { name: 'Sort field Birth date' }).check();
  const birthUp = ranking.getByRole('button', { name: 'Move Birth date up' });
  const birthDown = ranking.getByRole('button', { name: 'Move Birth date down' });
  await expect(ranking.getByRole('button', { name: 'Move Sitelink count up' })).toBeDisabled();
  await expect(birthDown).toBeDisabled();
  await birthUp.click();
  await expect(ranking.getByRole('listitem').first()).toContainText('Birth date');
  await expect(birthUp).toBeDisabled();
  await birthDown.click();
  await expect(ranking.getByRole('listitem').first()).toContainText('Sitelink count');
  await page.getByLabel('Editor password').fill('editor');
  await expect(save).toBeEnabled();
  await expect(save).not.toHaveAttribute('aria-describedby');
  await save.click();
  await expect.poll(() => saved?.ordering).toEqual(ordering);
  await page.reload();
  await page.getByRole('combobox', { name: 'Saved quiz', exact: true }).selectOption('Order painters');
  await expect(page.getByLabel('Cards per round', { exact: true })).toHaveValue('6');
  await expect(sortField).toBeHidden();
  await expect(ranking.getByRole('checkbox', { name: 'Sort field Sitelink count' })).toBeHidden();
  await orderingDisclosure.click();
  await expect(sortField).toBeChecked();
  await expect(orderingPanel.getByRole('combobox', { name: 'Direction for Birth date' })).toHaveValue('ASCENDING');
  await rankingDisclosure.click();
  await expect(sortField).toBeHidden();
  await expect(ranking.getByRole('combobox', { name: 'Direction for Sitelink count' })).toHaveValue('DESCENDING');
  await expect(ranking.getByRole('listitem').first()).toContainText('Sitelink count');
  await expect(ranking.getByRole('combobox', { name: 'Direction for Birth date' })).toHaveValue('DESCENDING');
  await page.goto('/play');
  await openDomain(page, 'Painting');
  await page.getByRole('button', { name: 'Play Order painters', exact: true }).click();
  await expect(page.getByRole('list', { name: 'Card order' }).getByRole('listitem')).toHaveCount(6);
  await page.getByRole('button', { name: 'Check', exact: true }).click();
  await expect(page.getByRole('status')).toHaveText('Correct order shown above.');
});

test('skipping a failed pairing clue removes only one matching answer', async ({ page }) => {
  await page.route('**/missing-pair.svg', route => route.fulfill({ status: 503 }));
  const quiz = { name: 'Match symbols', className: 'Element', mode: 'PAIRS' };
  await page.route('**/api/**', route => {
    switch (new URL(route.request().url()).pathname) {
      case '/api/quiz-setup': return route.fulfill({ json: { formats: [{ mode: 'PAIRS', label: 'Pairing' }] } });
      case '/api/saved-quizzes':
        return route.fulfill({ json: [{ domain: 'Periodic Table', quizzes: [quiz] }] });
      case '/api/saved-quizzes/play':
        return route.fulfill({ json: { ask: 'State', pairs: [
          { prompts: [{ name: 'Symbol', kind: 'image', url: '/missing-pair.svg' }], answer: 'Gas' },
          { prompts: [{ name: 'Symbol', kind: 'text', value: 'He' }], answer: 'Gas' }
        ] } });
      default: return route.fulfill({ status: 404 });
    }
  });

  await page.goto('/play');
  await openDomain(page, 'Periodic Table');
  await page.getByRole('button', { name: 'Play Match symbols', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Couldn’t load the prompt image');
  await page.getByRole('button', { name: 'Skip pair' }).click();
  const gas = page.getByRole('button', { name: 'Gas', exact: true });
  await expect(gas).toHaveCount(1);
  await page.getByRole('button', { name: 'He', exact: true }).click();
  await gas.click();
  await page.getByRole('button', { name: 'See results' }).click();
  await expect(page.getByText('1 matched', { exact: true })).toBeVisible();
  await expect(page.getByText('Pairs skipped: 1', { exact: true })).toBeVisible();
});
