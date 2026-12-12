<script>
  import QuizPrompt from './QuizPrompt.svelte';
  import RoundActions from './RoundActions.svelte';
  import QuizHint from './QuizHint.svelte';

  let { game, replay, leave, yesNo } = $props();
  let index = $state(0);
  let revealed = $state(0);
  let answer = $state(null);
  let shown = $state(false);
  let hintShown = $state(false);

  const round = $derived(game.rounds[index]);
  const visible = $derived(round?.steps.slice(0, revealed) ?? []);
  const fullyRevealed = $derived(revealed === round?.steps.length);
  const connected = $derived((round?.steps.length ?? 0) > 0);
  const answered = $derived(shown || answer !== null);

  function showAnswer() {
    shown = true;
    revealed = round.steps.length;
  }

  function choose(choice) {
    answer = choice;
    revealed = round.steps.length;
  }

  function advance() {
    index++;
    revealed = 0;
    answer = null;
    shown = false;
    hintShown = false;
  }
</script>

{#if round}
  <p class="progress">Round {index + 1} of {game.rounds.length}</p>
  <section class="game" aria-labelledby="connection-question">
    <h2 id="connection-question">{yesNo ? 'Are these two connected?' : 'How are these two connected?'}</h2>
    <div class="cards">
      <div class="card">
        <QuizPrompt fields={round.start} />
        {#if hintShown && round.startHint}<QuizHint field={round.startHint} />{/if}
      </div>
      <div class="card">
        <QuizPrompt fields={round.end} />
        {#if hintShown && round.endHint}<QuizHint field={round.endHint} />{/if}
      </div>
    </div>
    {#if yesNo && answered}
      <p role="status">
        {#if answer !== null}{answer === connected ? 'Correct.' : 'Incorrect.'}{/if}
        {connected ? 'These two are connected. Here is the shortest path.' : 'There is no path between them in the loaded data.'}
      </p>
    {/if}
    {#if visible.length}
      <ol aria-label="Revealed path" aria-live="polite">
        {#each visible as step}
          {@const arrow = step.forward ? '→' : '←'}
          <li><strong>{step.from}</strong> {arrow} {step.relationship} {arrow} <strong>{step.to}</strong></li>
        {/each}
      </ol>
    {/if}
    <RoundActions reveal={(yesNo ? answered : fullyRevealed) ? null : showAnswer}
      hint={!hintShown && (round.startHint || round.endHint) && !(yesNo ? answered : fullyRevealed) ? () => hintShown = true : null}
      advance={!yesNo || answered ? advance : null}
      advanceLabel={index + 1 < game.rounds.length ? 'Next round' : 'Finish'}>
      {#if yesNo}
        {#if !answered}
          <button onclick={() => choose(true)}>Yes</button>
          <button onclick={() => choose(false)}>No</button>
        {/if}
      {:else}
        <button onclick={() => revealed++} disabled={fullyRevealed}>Reveal next step</button>
      {/if}
    </RoundActions>
  </section>
{:else}
  <p>All rounds complete.</p>
  <div class="actions">
    <button class="primary" onclick={replay}>Play again</button>
    <button onclick={leave}>Saved quizzes</button>
  </div>
{/if}

<style>
  .progress { color: var(--muted); }
  .game { width: 100%; }
  h2 { margin: 0 0 12px; text-align: center; }
  .cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 12px; }
  .card { display: grid; align-content: center; justify-items: center; gap: 8px; min-height: 100px; padding: 14px; background: var(--panel); border: 1px solid var(--line); border-radius: var(--radius); }
  ol { padding-left: 26px; }
  li { margin: 5px 0; overflow-wrap: anywhere; }
  .actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin: 16px 0; }
  button { padding: 9px 13px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  button:disabled { opacity: 0.5; cursor: default; }
  .primary { background: var(--accent); color: white; }
</style>
