<script>
  import ImageCarousel from '$lib/ImageCarousel.svelte';
  import QuizPrompt from './QuizPrompt.svelte';
  import RoundActions from './RoundActions.svelte';
  import QuizHint from './QuizHint.svelte';
  import QuizPromptProblem from './QuizPromptProblem.svelte';
  import { promptRecovery } from './promptRecovery.svelte.js';

  let { game, replay, leave, finish = null, mode = 'ABCD' } = $props();
  let i = $state(0);
  let picked = $state(null);
  let shown = $state(false);
  let hintShown = $state(false);
  let score = $state(0);
  let search = $state('');
  let skipped = $state(0);
  const recovery = promptRecovery();
  let wrong = $state(null);

  const q = $derived(game.questions[i]);
  const done = $derived(i >= game.questions.length);
  const total = $derived(game.questions.length - skipped);
  const resolved = $derived(shown || picked !== null);
  const retry = $derived(mode === 'LIST' || mode === 'CATEGORIZE');
  const choices = $derived(game.choices ?? q?.options?.map((value, index) => ({
    value, label: value, images: q.optionImages?.[index], fields: q.optionFields?.[index]
  })) ?? []);
  const correct = $derived(q?.correctAnswers ?? [q?.answer]);
  const visible = $derived(choices.filter((choice) => shown ? correct.includes(choice.value)
    : choice.label.toLowerCase().includes(search.trim().toLowerCase())));

  function pick(option) {
    if (resolved || recovery.current) return;
    if (retry && !correct.includes(option)) {
      wrong = option;
      return;
    }
    picked = option;
    wrong = null;
    if (correct.includes(option)) score++;
  }

  function next() {
    recovery.clear();
    picked = null;
    shown = false;
    hintShown = false;
    search = '';
    wrong = null;
    i++;
    if (i === game.questions.length) finish?.(`Trial complete. Score ${score} of ${total}.`);
  }

  function skipQuestion() {
    if (picked !== null && correct.includes(picked)) score--;
    skipped++;
    next();
  }
</script>

{#if done}
  <div class="results">
    <div class="big">{score} / {total}</div>
    <p class="hint">{total && score === total ? 'Perfect!' : 'Quiz finished.'}</p>
    <div class="row">
      <button class="primary" onclick={replay}>Play again</button>
      <button class="ghost" onclick={leave}>Saved quizzes</button>
    </div>
  </div>
{:else}
  <p class="progress">Question {i + 1} of {game.questions.length} · Score {score}</p>
  <div class="card">
    {#key i}
      <div class="prompt" inert={!!recovery.current}>
        <QuizPrompt fields={q.prompts} onFailure={recovery.report} />
      </div>
    {/key}
    <QuizPromptProblem {recovery} skip={skipQuestion} {leave} />
    {#if skipped}<p role="status">Questions skipped: {skipped}</p>{/if}
    <p class="ask">
      {!game.classAnswer && mode !== 'CATEGORIZE' && q.prompts.length === 1 && ['image', 'images', 'blind-map'].includes(q.prompts[0].kind)
        ? 'Which one is this?'
        : `Which ${game.ask}?`}
    </p>

    {#if mode === 'LIST' && !resolved}
      <label class="search">Search answers <input type="search" bind:value={search} /></label>
    {/if}
    <div class="options" class:list={mode === 'LIST'}>
      {#each (shown && !retry ? choices : visible) as option (option.value)}
        <div
          class="opt"
          class:correct={resolved && correct.includes(option.value)}
          class:wrong={wrong === option.value || (picked === option.value && !correct.includes(option.value))}
          class:disabled={resolved || !!recovery.current}
          aria-disabled={resolved || !!recovery.current}
          role="button"
          tabindex={resolved || recovery.current ? -1 : 0}
          onclick={(event) => { if (!event.target.closest('a, button')) pick(option.value); }}
          onkeydown={(event) => {
            if (event.target !== event.currentTarget || !['Enter', ' '].includes(event.key)) return;
            event.preventDefault();
            pick(option.value);
          }}
        >
          {#if option.images?.length}
            <ImageCarousel urls={option.images} maxWidth="100%" maxHeight="150px" />
          {:else if option.fields?.length}
            <QuizPrompt fields={option.fields} compact />
          {:else}
            {option.label}
          {/if}
          {#if shown && correct.includes(option.value)}<span class="answer-label">Answer</span>{/if}
        </div>
      {/each}
    </div>

    {#if !visible.length && mode === 'LIST'}<p role="status">No answers match your search.</p>{/if}
    {#if wrong}<p role="status">Try another answer.</p>{/if}
    {#if shown}<p role="status">Answer shown.</p>{/if}
    {#if hintShown && q.hint}<QuizHint field={q.hint.field} example={q.hint.example} />{/if}
    {#if !recovery.current}
      <RoundActions reveal={resolved ? null : () => { wrong = null; shown = true; }} advance={resolved ? next : null}
        hint={!resolved && !hintShown && q.hint ? () => hintShown = true : null}
        advanceLabel={i + 1 < game.questions.length ? 'Next' : finish ? 'Finish trial' : 'See results'} />
    {/if}
  </div>
{/if}

<style>
  .progress { color: var(--muted); text-align: center; }
  .card {
    width: 100%;
    max-width: 460px;
    background: var(--panel);
    border: 1px solid var(--line);
    border-radius: var(--radius);
    box-shadow: var(--shadow);
    padding: 22px;
    text-align: center;
  }
  .prompt {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 12px;
    min-height: 160px;
    padding: 12px;
    background: #fff;
    border-radius: var(--radius-sm);
  }
  .ask { color: var(--muted); margin: 14px 0 16px; }

  .options { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
  .options.list { grid-template-columns: 1fr; max-height: 340px; overflow-y: auto; }
  .search { display: grid; gap: 4px; text-align: left; margin-bottom: 10px; color: var(--muted); }
  .search input { width: 100%; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .opt {
    padding: 12px;
    border: 1px solid var(--line-strong);
    border-radius: var(--radius-sm);
    background: #fff;
    font-weight: 500;
    cursor: pointer;
    text-align: center;
  }
  .opt:hover:not(.disabled) { border-color: var(--accent); background: var(--accent-weak); }
  .opt.disabled { cursor: default; }
  .opt.correct { background: #e7f7ec; border-color: #34a853; color: #14702f; }
  .answer-label { display: block; font-size: 0.8rem; }
  .opt.wrong { background: #fdecea; border-color: #d93025; color: #b3271e; }

  .primary {
    padding: 10px 18px;
    border-radius: var(--radius-sm);
    background: var(--accent);
    color: #fff;
    font-weight: 600;
  }
  .primary:disabled { opacity: 0.5; cursor: default; }
  .ghost { padding: 10px 18px; border-radius: var(--radius-sm); border: 1px solid var(--line-strong); }

  .results { text-align: center; padding-top: 30px; }
  .results .big { font-size: 2.6rem; font-weight: 700; }
  .row { display: flex; gap: 10px; justify-content: center; margin-top: 14px; }

  .hint { color: var(--muted); }

  @media (max-width: 720px) {
    .card { padding: 16px 14px; }
    .options { grid-template-columns: 1fr; }
  }
</style>
