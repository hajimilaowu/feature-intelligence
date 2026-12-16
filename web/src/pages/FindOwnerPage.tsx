import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { api } from '../api';
import type { LookupContact, LookupResult } from '../types';
import { LookupDetails } from '../components/LookupDetails';
import { GlossaryPanel } from '../components/GlossaryPanel';
import { statusLabel } from '../labels';

/**
 * The landing page: one search box for anyone, including testers and people who don't read code. Type what you see
 * on the screen ("岗位管理"), a class, an API path, a ticket or paste an error; get who to message and how.
 */
export function FindOwnerPage({ project }: { project: string }) {
  const [q, setQ] = useState('');
  const [result, setResult] = useState<LookupResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [examples, setExamples] = useState<string[]>([]);
  const input = useRef<HTMLTextAreaElement>(null);
  const [glossaryOpen, setGlossaryOpen] = useState(false);
  const [suggestedTerm, setSuggestedTerm] = useState<string | undefined>(undefined);

  useEffect(() => {
    let live = true;
    setExamples([]);
    setResult(null);
    api
      .lookupExamples(project)
      .then((xs) => live && setExamples(Array.isArray(xs) ? xs : []))
      .catch(() => live && setExamples([]));
    return () => {
      live = false;
    };
  }, [project]);

  const ask = (question: string) => {
    const text = question.trim();
    if (!text) return;
    setQ(text);
    setBusy(true);
    setError(null);
    api
      .lookup(project, text)
      .then(setResult)
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };

  const submit = (e: FormEvent) => {
    e.preventDefault();
    ask(q);
  };

  // Enter searches; Shift+Enter starts a new line, and a pasted error keeps its lines.
  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      ask(q);
    }
  };

  return (
    <section className="find" aria-label="找负责人">
      <h1 className="find-title">这个功能是谁负责的？</h1>
      <p className="muted find-lead">输入页面上的功能名称、菜单名，或者粘贴报错、接口地址、工单号，直接找到负责的开发，私信他就行。</p>
      <form onSubmit={submit} className="find-form" role="search">
        <textarea
          ref={input}
          value={q}
          onChange={(e) => setQ(e.target.value)}
          onKeyDown={onKeyDown}
          placeholder="例如：岗位管理"
          aria-label="要查找的功能、名称或报错"
          rows={q.includes('\n') ? 6 : 1}
          maxLength={8000}
          autoFocus
        />
        <button type="submit" disabled={busy || q.trim() === ''}>
          {busy ? '查找中…' : '查找'}
        </button>
      </form>
      {!result && examples.length > 0 && (
        <p className="muted examples">
          试试：
          {examples.map((x) => (
            <button key={x} type="button" className="link" onClick={() => ask(x)}>
              {x}
            </button>
          ))}
        </p>
      )}
      {error && <p className="error">{error}</p>}
      {result && (
        <FindAnswer
          result={result}
          onTeach={() => {
            setSuggestedTerm(businessWord(result.query));
            setGlossaryOpen(true);
          }}
        />
      )}
      <details className="find-glossary" open={glossaryOpen} onToggle={(e) => setGlossaryOpen(e.currentTarget.open)}>
        <summary>业务词表：搜不到业务叫法时，教它一次</summary>
        {glossaryOpen && (
          <GlossaryPanel project={project} suggestedTerm={suggestedTerm} onChanged={() => result && ask(result.query)} />
        )}
      </details>
    </section>
  );
}

function FindAnswer({ result, onTeach }: { result: LookupResult; onTeach: () => void }) {
  const [primary, backup] = result.contacts;
  const nothing = result.targets.length === 0;
  return (
    <div className="find-result" aria-label="查找结果">
      {nothing ? (
        <div className="find-empty">
          {result.hints.map((h) => (
            <p key={h}>{h}</p>
          ))}
          {!result.query.includes('\n') && (
            <button type="button" onClick={onTeach}>
              把它加入业务词表
            </button>
          )}
        </div>
      ) : (
        <>
          {primary ? (
            <ContactCard contact={primary} label="找 TA" main />
          ) : (
            result.answer && <p className="answer">{result.answer}</p>
          )}
          {backup && <ContactCard contact={backup} label="TA 不在时找" />}
          {result.features.length > 0 && (
            <div className="find-features">
              <h3>这是什么功能</h3>
              <ul>
                {result.features.map((f) => (
                  <li key={f.key}>
                    <strong>{f.name}</strong> <span className="muted">{f.key}</span>{' '}
                    <span className="badge">{statusLabel[f.status] ?? f.status}</span>
                    {f.description && <p className="muted">{f.description}</p>}
                  </li>
                ))}
              </ul>
            </div>
          )}
          {result.hints.length > 0 && (
            <ul className="find-hints muted" aria-label="查找依据">
              {result.hints.map((h) => (
                <li key={h}>{h}</li>
              ))}
            </ul>
          )}
          <details className="find-details">
            <summary>为什么是 TA？查看全部依据</summary>
            <LookupDetails result={result} />
          </details>
        </>
      )}
    </div>
  );
}

/** The words of a question without the question part: "汇率报价谁负责？" → "汇率报价". */
export function businessWord(question: string): string {
  return question
    .replace(/(最近)?(是)?谁(在)?(负责|做的|改了|改的|依赖|维护|写的|开发的)?|找谁|负责人|[？?。！!，,]/g, ' ')
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .join(' ')
    .slice(0, 100);
}

/** Only links that open a chat or a page; never script or data URLs, whatever the server was configured with. */
export function safeChatUrl(url: string | null): string | null {
  if (!url) return null;
  try {
    const protocol = new URL(url).protocol.toLowerCase();
    return ['javascript:', 'data:', 'vbscript:', 'file:', 'blob:'].includes(protocol) ? null : url;
  } catch {
    return null;
  }
}

function ContactCard({ contact, label, main }: { contact: LookupContact; label: string; main?: boolean }) {
  const [copied, setCopied] = useState(false);
  const chatUrl = safeChatUrl(contact.chatUrl);
  const copy = () => {
    if (!contact.chatHandle) return;
    navigator.clipboard
      ?.writeText(contact.chatHandle)
      .then(() => setCopied(true))
      .catch(() => setCopied(false));
  };
  return (
    <div className={main ? 'contact main' : 'contact'} aria-label={`${label}：${contact.name}`}>
      <div className="contact-head">
        <span className="contact-label">{label}</span>
        <strong className="contact-name">{contact.name}</strong>
        <span className="muted">{contact.reason}</span>
      </div>
      <div className="contact-ways">
        {chatUrl && (
          <a className="button" href={chatUrl} target="_blank" rel="noopener noreferrer">
            在{contact.chatName}里私信
          </a>
        )}
        {contact.chatHandle ? (
          <span>
            {contact.chatName}：<code>{contact.chatHandle}</code>{' '}
            <button type="button" className="link" onClick={copy}>
              {copied ? '已复制' : '复制'}
            </button>
          </span>
        ) : (
          <span className="muted">还没填{contact.chatName}账号</span>
        )}
        {contact.email && (
          <span>
            邮箱：<a href={`mailto:${contact.email}`}>{contact.email}</a>
          </span>
        )}
      </div>
    </div>
  );
}
