import type { Message, ToolCall } from '../api.ts';

/**
 * One beat of a fake job: the worker doing something besides asking the model, the agent writing
 * (streamed into `partial`, then kept as a message, with any tools it calls), or a tool answering.
 */
export type Beat =
  | { readonly kind: 'step'; readonly text: string; readonly ticks: number }
  | { readonly kind: 'say'; readonly content: string; readonly calls?: readonly ToolCall[] }
  | {
      readonly kind: 'answer';
      readonly id: string;
      readonly content: string;
      readonly ticks: number;
      /** What the tool does to the task's repositories, which writes its answer. */
      readonly effect?: Effect;
    };

/** A push to a repository's branch, opening its draft pull request the first time, or its CI. */
export type Effect =
  | { readonly kind: 'push'; readonly repository: string }
  | {
      readonly kind: 'checks';
      readonly repository: string;
      readonly passed: boolean;
      readonly failure?: string;
    };

let callCount = 0;

const toolCall = (name: string, args: Record<string, string>): ToolCall => ({
  id: `call_${(callCount += 1)}`,
  function: { name, arguments: JSON.stringify(args) },
});

/** The agent calls one tool, which answers after [ticks]. */
function use(
  content: string,
  name: string,
  args: Record<string, string>,
  answer: string,
  ticks = 1,
  effect?: Effect,
): Beat[] {
  const call = toolCall(name, args);
  return [
    { kind: 'say', content, calls: [call] },
    { kind: 'answer', id: call.id, content: answer, ticks, ...(effect ? { effect } : {}) },
  ];
}

const slug = (title: string) =>
  title
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '')
    .slice(0, 40);

/** What an agent working on a task does, in each of its repositories, ending with submitting. */
export function workScript(
  title: string,
  repositories: readonly string[],
  options: { readonly ciFailsOnce?: boolean } = {},
): Beat[] {
  const file = `src/${slug(title).split('-').slice(0, 2).join('-') || 'change'}.ts`;
  const beats: Beat[] = [
    { kind: 'step', text: 'Starting the sandbox', ticks: 3 },
    { kind: 'step', text: 'Bringing the repositories in', ticks: 2 },
  ];

  for (const repository of repositories) {
    beats.push(
      ...use(
        `Let me look at how \`${repository}\` is laid out first.`,
        'run',
        { command: 'git log --oneline -3 && ls', directory: repository },
        'a1b2c3d Tidy the build\n9f8e7d6 Add the settings page\n5a4b3c2 First commit\nREADME.md\npackage.json\nsrc\ntest',
      ),
      ...use(
        `I'll read the code this touches.`,
        'read_file',
        { path: `${repository}/${file}` },
        `export function handle(input: string) {\n  return input.trim();\n}\n`,
      ),
      ...use(
        `Now the change itself: ${title.toLowerCase()}.`,
        'write_file',
        {
          path: `${repository}/${file}`,
          content: `export function handle(input: string) {\n  const value = input.trim();\n  if (value === '') throw new Error('Nothing to handle');\n  return value;\n}\n`,
        },
        'Written.',
      ),
      ...use(
        'Running the tests to check it.',
        'run',
        { command: 'npm test', directory: repository },
        'Exit code 0\n\n> test\n> vitest run\n\n ✓ test/handle.test.ts (4 tests) 12ms\n\n Test Files  1 passed (1)\n      Tests  4 passed (4)',
        4,
      ),
      ...use('Tests pass. Committing and pushing.', 'push', { repository }, '', 2, {
        kind: 'push',
        repository,
      }),
      ...use('Waiting for CI.', 'wait_for_checks', { repository }, '', 6, {
        kind: 'checks',
        repository,
        passed: !(options.ciFailsOnce && repository === repositories[0]),
        failure: `lint: \`${file}:1\` 'format' is defined but never used`,
      }),
    );
    if (options.ciFailsOnce && repository === repositories[0]) {
      beats.push(
        ...use(
          'CI failed on lint: an unused import I left behind. Removing it.',
          'write_file',
          { path: `${repository}/${file}`, content: '// without the unused import' },
          'Written.',
        ),
        ...use(
          'Running lint locally first this time.',
          'run',
          { command: 'npm run lint', directory: repository },
          'Exit code 0',
          2,
        ),
        ...use('Pushing the fix.', 'push', { repository }, '', 2, { kind: 'push', repository }),
        ...use('Waiting for CI again.', 'wait_for_checks', { repository }, '', 6, {
          kind: 'checks',
          repository,
          passed: true,
        }),
      );
    }
  }

  beats.push({
    kind: 'say',
    content: `Done: ${title.toLowerCase()}, with a test for the new case. CI is green in ${repositories.join(' and ')}, so this revision goes to review.`,
  });
  return beats;
}

/** What an AI reviewing a task's work does, approving it or asking for changes. */
export function reviewScript(repositories: readonly string[], approved: boolean): Beat[] {
  const repository = repositories[0] ?? 'acme/web';
  return [
    { kind: 'step', text: 'Starting the sandbox', ticks: 2 },
    ...use(
      'Reading the diff.',
      'run',
      { command: 'git diff origin/main --stat', directory: repository },
      ' src/handle.ts       | 4 +++-\n test/handle.test.ts | 9 +++++++++\n 2 files changed, 12 insertions(+), 1 deletion(-)',
    ),
    ...use(
      'Running the tests myself.',
      'run',
      { command: 'npm test', directory: repository },
      'Exit code 0\n\n Tests  4 passed (4)',
      3,
    ),
    ...(approved
      ? use(
          'The change is small, tested and does what the task asks.',
          'approve',
          { summary: 'Read the diff and ran the tests: the change is covered and correct.' },
          'Approved.',
        )
      : use(
          'The empty input case throws, but callers don’t expect that.',
          'request_changes',
          {
            feedback:
              'Return `null` for empty input instead of throwing: `Form.tsx` calls this on every keystroke.',
          },
          'Sent back to the agent.',
        )),
  ];
}

/** What publishing does: open or update a pull request in each repository. */
export const publishScript = (): Beat[] => [
  { kind: 'step', text: 'Marking the pull requests ready for review', ticks: 3 },
];

/** The message a job starts with, which says what started it. */
export const startingMessage = (content: string): Message => ({ role: 'user', content });

/** What the agent does to answer the person's question about a revision: reads, and answers. */
export function questionScript(question: string, revision: number): Beat[] {
  return [
    { kind: 'step', text: 'Starting the sandbox', ticks: 2 },
    ...use(
      'Let me check the code at this revision.',
      'run',
      { command: 'git show --stat HEAD' },
      ' src/settings/Settings.tsx | 84 ++++++++++++-------\n test/settings.test.tsx    | 41 ++++++++++\n 2 files changed, 98 insertions(+), 27 deletions(-)',
      2,
    ),
    {
      kind: 'say',
      content: `At revision ${revision}: ${question.toLowerCase().includes('test') ? 'yes, `test/settings.test.tsx` has a test per section (\u201csaves Profile on its own\u201d and so on), and one where a failing section leaves the others saved.' : 'each section keeps its own draft state, so a failing save shows its error inline and leaves the other sections as they were.'}\n\nI haven\u2019t changed anything. If you want it to work differently, send a change request and I\u2019ll make a new revision.`,
    },
  ];
}
