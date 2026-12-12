<script>
  import QuizPrompt from './QuizPrompt.svelte';

  let { game, replay, leave } = $props();
  let index = $state(0);
  let revealed = $state(0);

  const round = $derived(game.rounds[index]);
  const visible = $derived(round?.steps.slice(0, revealed) ?? []);
  const fullyRevealed = $derived(revealed === round?.steps.length);

  function advance() {
    index++;
    revealed = 0;
  }
</script>

{#if round}
  <p class="progress">Round {index + 1} of {game.rounds.length}</p>
  <section class="game" aria-label="Find the connection">
    <h2>How are these two connected?</h2>
    <div class="cards">
      <div class="card"><QuizPrompt fields={round.start} /></div>
      <div class="card"><QuizPrompt fields={round.end} /></div>
    </div>
    {#if visible.length}
      <ol aria-label="Revealed path" aria-live="polite">
        {#each visible as step}
          {@const arrow = step.forward ? '→' : '←'}
          <li><strong>{step.from}</strong> {arrow} {step.relationship} {arrow} <strong>{step.to}</strong></li>
        {/each}
      </ol>
    {/if}
    <div class="actions">
      <button onclick={() => revealed++} disabled={fullyRevealed}>Reveal next step</button>
      <button onclick={() => revealed = round.steps.length} disabled={fullyRevealed}>Reveal full path</button>
      <button class="primary" onclick={advance}>{index + 1 < game.rounds.length ? 'Next round' : 'Finish'}</button>
    </div>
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
