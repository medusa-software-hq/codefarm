import { useState } from 'react';
import { type Task, approve, sendFeedback } from '../api.ts';
import { MarkdownEditor } from '../ui/Markdown.tsx';
import { Action } from '../ui/Tip.tsx';

/**
 * The box the person answers a task's work in: while it waits for their review, to request
 * changes or approve it; while its agent waits, having ended without submitting, to tell it how to
 * go on.
 */
export function Composer({
  task,
  blocked,
  act,
}: {
  readonly task: Task;
  /** Why the task can't be acted on now, or null when it can. */
  readonly blocked: string | null;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [text, setText] = useState('');
  const empty = text.trim() === '' ? 'Write what to change first.' : null;
  const send = () =>
    void act(async () => {
      await sendFeedback(task.id, text);
      setText('');
    });
  const reviewing = task.stage === 'human_review';

  return (
    <div className="composer">
      <MarkdownEditor
        value={text}
        onChange={setText}
        placeholder={reviewing ? 'Leave a comment' : 'Tell the agent how to go on'}
        footer={
          <>
            <span className="muted">Markdown</span>
            <span className="spacer" />
            {reviewing ? (
              <>
                <Action
                  blocked={blocked ?? empty}
                  title="Request changes"
                  tip="Sends your comment to the agent, which works on the task again."
                  onClick={send}
                >
                  ✎ Request changes
                </Action>
                <Action
                  className="primary"
                  blocked={
                    blocked ?? (empty === null ? 'Approving doesn’t send a comment yet.' : null)
                  }
                  title="Approve and publish"
                  tip="Publishes the work as pull requests."
                  onClick={() => void act(() => approve(task.id))}
                >
                  ✓ Approve and publish
                </Action>
              </>
            ) : (
              <Action
                className="primary"
                blocked={blocked ?? (empty === null ? null : 'Write what to do first.')}
                tip="Sends it to the agent, which works on the task again."
                onClick={send}
              >
                Send
              </Action>
            )}
          </>
        }
      />
    </div>
  );
}
