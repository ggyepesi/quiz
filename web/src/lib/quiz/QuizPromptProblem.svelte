<script>
  import QuizProblem from './QuizProblem.svelte';

  let { recovery, skip, leave, skipLabel = 'Skip question' } = $props();
</script>

{#if recovery.current}
  {@const issue = recovery.current}
  <QuizProblem message={issue.message} actions={[
    { label: issue.retryLabel ?? 'Retry', run: recovery.retry },
    { label: 'Keep question', run: () => recovery.dismiss() },
    { label: skipLabel, run: () => skip(issue.item) },
    { label: 'End quiz', run: leave }
  ]} />
{/if}
