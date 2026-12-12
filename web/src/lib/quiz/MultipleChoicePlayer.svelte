<script>
  import ImageCarousel from '$lib/ImageCarousel.svelte';
  import QuizPrompt from './QuizPrompt.svelte';
  import RoundActions from './RoundActions.svelte';
  import QuizHint from './QuizHint.svelte';

  let { game, replay, leave } = $props();
  let i = $state(0);
  let picked = $state(null);
  let shown = $state(false);
  let hintShown = $state(false);
  let score = $state(0);

  const q = $derived(game.questions[i]);
  const done = $derived(i >= game.questions.length);
  const resolved = $derived(shown || picked !== null);

  function pick(option) {
    if (resolved) return;
    picked = option;
    if (option === q.answer) score++;
  }

  function next() {
    picked = null;
    shown = false;
    hintShown = false;
    i++;
  }
</script>

{#if done}
  <div class="results">
    <div class="big">{score} / {game.questions.length}</div>
    <p class="hint">{score === game.questions.length ? 'Perfect!' : 'Nice try.'}</p>
    <div class="row">
      <button class="primary" onclick={replay}>Play again</button>
      <button class="ghost" onclick={leave}>Saved quizzes</button>
    </div>
  </div>
{:else}
  <p class="progress">Question {i + 1} of {game.questions.length} · Score {score}</p>
  <div class="card">
    <div class="prompt">
      <QuizPrompt fields={q.prompts} />
    </div>
    <p class="ask">
      {q.prompts.length === 1 && (q.prompts[0].kind === 'image' || q.prompts[0].kind === 'images')
        ? 'Which one is this?'
        : `Which ${game.ask}?`}
    </p>

    <div class="options" class:image-options={q.optionImages}>
      {#each q.options as opt, oi}
        <div
          class="opt"
          class:correct={resolved && opt === q.answer}
          class:wrong={picked === opt && opt !== q.answer}
          class:disabled={resolved}
          aria-disabled={resolved}
          role="button"
          tabindex="0"
          onclick={() => pick(opt)}
          onkeydown={(e) => e.key === 'Enter' && pick(opt)}
        >
          {#if q.optionImages && q.optionImages[oi] && q.optionImages[oi].length}
            <ImageCarousel urls={q.optionImages[oi]} maxWidth="100%" maxHeight="150px" />
          {:else}
            {opt}
          {/if}
          {#if shown && opt === q.answer}<span class="answer-label">Answer</span>{/if}
        </div>
      {/each}
    </div>

    {#if shown}<p role="status">Answer shown.</p>{/if}
    {#if hintShown && q.hint}<QuizHint field={q.hint.field} example={q.hint.example} />{/if}
    <RoundActions reveal={resolved ? null : () => shown = true} advance={resolved ? next : null}
      hint={!resolved && !hintShown && q.hint ? () => hintShown = true : null}
      advanceLabel={i + 1 < game.questions.length ? 'Next' : 'See results'} />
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
  .opt.disabled { cursor: default; pointer-events: none; }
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
