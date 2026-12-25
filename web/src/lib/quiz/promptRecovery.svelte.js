export function promptRecovery() {
  let issues = $state.raw([]);

  return {
    get current() { return issues[0]; },
    report(issue, item) {
      issues = [...issues, { ...issue, item }];
    },
    retry() {
      const current = issues[0];
      issues = issues.slice(1);
      current?.retry();
    },
    dismiss() {
      issues = issues.slice(1);
    },
    remove(item) {
      issues = issues.filter(issue => issue.item !== item);
    },
    clear() {
      issues = [];
    }
  };
}
