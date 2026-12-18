<script>
  import { onMount } from 'svelte';
  import QuizPrompt from './QuizPrompt.svelte';
  import RoundActions from './RoundActions.svelte';
  import QuizHint from './QuizHint.svelte';

  const ROUND = 4;
  const COLORS = ['#34a853', '#1a73e8', '#d93025', '#9334e6', '#e8710a', '#0891b2', '#b8860b'];
  let { game, replay, leave } = $props();
  let roundIdx = $state(0);
  let left = $state([]);
  let right = $state([]);
  let selected = $state(null);
  let colorIdx = $state(0);
  let wrong = $state(null);
  let score = $state(0);
  let shown = $state(false);

  const roundCount = $derived(Math.ceil(game.pairs.length / ROUND));
  const roundSolved = $derived(left.length > 0 && left.every((item) => item.matched));
  const done = $derived(roundIdx >= roundCount);

  onMount(() => setupRound(0));

  function shuffle(a) {
    for (let i = a.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [a[i], a[j]] = [a[j], a[i]];
    }
    return a;
  }

  function setupRound(idx) {
    const slice = game.pairs.slice(idx * ROUND, idx * ROUND + ROUND);
    left = slice.map((p) => ({ prompts: p.prompts, answer: p.answer, hint: p.hint, hintShown: false, matched: false, color: null }));
    right = shuffle(slice).map((pair) => ({
      answer: pair.answer, fields: pair.answerFields, matched: false, color: null
    }));
    selected = null;
    wrong = null;
    shown = false;
  }

  function clickLeft(i) {
    if (left[i].matched) return;
    selected = selected === i ? null : i;
  }

  function clickRight(j) {
    if (right[j].matched || selected === null) return;
    if (left[selected].answer === right[j].answer) {
      matchPair(left[selected], right[j]);
      score++;
      selected = null;
    } else {
      wrong = { l: selected, r: j };
      const sel = selected;
      selected = null;
      setTimeout(() => {
        if (wrong && wrong.l === sel && wrong.r === j) wrong = null;
      }, 550);
    }
  }

  function matchPair(prompt, answer) {
    const color = COLORS[colorIdx++ % COLORS.length];
    const pair = left.indexOf(prompt) + 1;
    Object.assign(prompt, { matched: true, color, pair });
    Object.assign(answer, { matched: true, color, pair });
  }

  function showAnswer() {
    selected = null;
    wrong = null;
    for (const prompt of left.filter((item) => !item.matched)) {
      matchPair(prompt, right.find((item) => !item.matched && item.answer === prompt.answer));
    }
    shown = true;
  }

  function next() {
    roundIdx++;
    if (roundIdx < roundCount) setupRound(roundIdx);
  }

</script>

{#if done}
  <div class="results">
    <div class="big">{score} matched</div>
    <p class="hint">Nicely paired!</p>
    <div class="row">
      <button class="primary" onclick={replay}>Play again</button>
      <button class="ghost" onclick={leave}>Saved quizzes</button>
    </div>
  </div>
{:else}
  <p class="progress">Round {roundIdx + 1} of {roundCount} · Matched {score}</p>
  <div class="board">
    <p class="ask">Match each item to its <strong>{game.ask}</strong></p>
    <div class="cols">
      <div class="col">
        {#each left as item, i}
          <!-- a div (not button) so the corner zoom button can nest: click
               the cell to select, click ⛶ to zoom -->
          <div
            class="cell prompt-cell"
            class:sel={selected === i}
            class:matched={item.matched}
            class:wrong={wrong && wrong.l === i}
            style={item.matched ? `border-color:${item.color}; box-shadow: inset 0 0 0 2px ${item.color}` : ''}
            role="button"
            tabindex={item.matched ? -1 : 0}
            onclick={(event) => { if (!event.target.closest('a, button')) clickLeft(i); }}
            onkeydown={(e) => { if (e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); clickLeft(i); } }}
          >
            <QuizPrompt fields={item.prompts} compact />
            {#if shown}<span class="pair-number">Pair {item.pair}</span>{/if}
          </div>
          {#if item.hintShown}<QuizHint field={item.hint} />{/if}
        {/each}
      </div>
      <div class="col">
        {#each right as item, j}
          <div
            class="cell answer-cell"
            class:matched={item.matched}
            class:wrong={wrong && wrong.r === j}
            style={item.matched ? `border-color:${item.color}; box-shadow: inset 0 0 0 2px ${item.color}` : ''}
            role="button"
            tabindex={item.matched ? -1 : 0}
            aria-disabled={item.matched}
            onclick={(event) => { if (!event.target.closest('a, button')) clickRight(j); }}
            onkeydown={(e) => { if (e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); clickRight(j); } }}
          >
            {#if item.fields?.length}
              <QuizPrompt fields={item.fields} compact />
            {:else}
              {item.answer}
            {/if}
            {#if shown}<span class="pair-number">Pair {item.pair}</span>{/if}
          </div>
        {/each}
      </div>
    </div>

    {#if shown}<p role="status">Matching pairs shown.</p>{/if}
    <RoundActions reveal={roundSolved ? null : showAnswer} advance={roundSolved ? next : null}
      hint={left[selected]?.hint && !left[selected].hintShown ? () => left[selected].hintShown = true : null}
      advanceLabel={roundIdx + 1 < roundCount ? 'Next round' : 'See results'} />
  </div>
{/if}

<style>
  .progress { color: var(--muted); text-align: center; }
  .board { width: 100%; max-width: 640px; }
  .ask { color: var(--muted); text-align: center; margin: 0 0 16px; }
  .cols { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
  .col { display: flex; flex-direction: column; gap: 10px; }
  .cell {
    min-height: 60px; padding: 10px; display: flex; align-items: center; justify-content: center;
    gap: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm);
    background: #fff; font-weight: 500; text-align: center; transition: background 0.12s, border-color 0.12s;
  }
  .cell { cursor: pointer; }
  .cell:hover:not(:disabled):not(.matched) { border-color: var(--accent); background: var(--accent-weak); }
  .cell:disabled { cursor: default; }
  .prompt-cell { position: relative; }
  .cell.sel { border-color: var(--accent); background: var(--accent-weak); box-shadow: inset 0 0 0 2px var(--accent); }
  .cell.matched { opacity: 0.92; cursor: default; }
  .pair-number { color: var(--muted); font-size: 0.8rem; }
  .cell.wrong { background: #fdecea; border-color: #d93025; animation: shake 0.3s; }
  @keyframes shake { 0%,100%{transform:translateX(0)} 25%{transform:translateX(-4px)} 75%{transform:translateX(4px)} }

  .primary { padding: 10px 18px; border-radius: var(--radius-sm); background: var(--accent); color: #fff; font-weight: 600; }
  .primary:disabled { opacity: 0.5; cursor: default; }
  .ghost { padding: 10px 18px; border-radius: var(--radius-sm); border: 1px solid var(--line-strong); }

  .results { text-align: center; padding-top: 30px; }
  .results .big { font-size: 2.4rem; font-weight: 700; }
  .row { display: flex; gap: 10px; justify-content: center; margin-top: 14px; }

  .hint { color: var(--muted); }

  @media (max-width: 720px) {
    .cols { gap: 8px; }
    .cell { min-height: 52px; padding: 8px; font-size: 0.92rem; }
  }
</style>
