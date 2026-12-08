// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Assistant } from './Assistant';
import { AssistantProvider } from './AssistantProvider';

// Really 의 기억 줄과 「기억한 것」 (agent-secretary.md 3.2)

const { api, invalidateAll, session } = vi.hoisted(() => ({
  api: {
    assistant: { chat: vi.fn() },
    memories: { list: vi.fn(), remove: vi.fn() },
    questions: { list: vi.fn() }
  },
  invalidateAll: vi.fn(),
  session: { status: 'signedIn', batchId: 'batch-1', batchStatus: 'ready', setBatchId: vi.fn(), reloadBatch: vi.fn() }
}));

vi.mock('../../api', async () => ({
  api,
  invalidateAll,
  ApiRequestError: (await vi.importActual<typeof import('../../api/contract')>('../../api/contract')).ApiRequestError
}));
vi.mock('../../contexts/SessionContext', () => ({ useSession: () => session }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let container: HTMLDivElement;
let root: Root;

const mount = async () => {
  await act(async () => {
    root.render(
      <MemoryRouter initialEntries={['/questions']} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <AssistantProvider>
          <Assistant />
        </AssistantProvider>
      </MemoryRouter>
    );
  });
  await click(container.querySelector('button[aria-label="비서에게 묻기"]') as HTMLButtonElement);
};

const click = async (element: HTMLElement) => {
  await act(async () => {
    element.click();
  });
};

const button = (label: string) =>
[...container.querySelectorAll('button')].find((element) => element.textContent === label) as HTMLButtonElement;

const say = async (message: string) => {
  const input = container.querySelector('input[aria-label="비서에게 물을 말"]') as HTMLInputElement;
  await act(async () => {
    // React 가 값 바뀜을 알아채게 원래 setter 로 넣는다
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, message);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await act(async () => {
    input.form?.requestSubmit();
  });
};

beforeEach(() => {
  vi.resetAllMocks();
  // jsdom 에는 없다. 패널이 새 말이 오면 맨 아래로 내린다
  Element.prototype.scrollIntoView = vi.fn();
  vi.useFakeTimers({ shouldAdvanceTime: true });
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.useRealTimers();
});

describe('Really 의 기억', () => {
  it('저장한 기억을 답 아래에 알리고, 지우면 지운 줄로 남긴다', async () => {
    api.assistant.chat.mockResolvedValue({
      answer: '스타벅스 센텀점은 거래처 미팅용으로 기억해 두었습니다.',
      proposals: [],
      traceId: 't',
      memoryUpdates: [{ op: 'ADD', id: 'mem-1', fact: '스타벅스 센텀점은 거래처 미팅용' }]
    });
    api.memories.remove.mockResolvedValue(undefined);
    await mount();

    await say('스타벅스 센텀점은 거의 거래처 미팅할 때만 가');
    await act(async () => {
      await vi.advanceTimersByTimeAsync(100);
    });

    expect(container.textContent).toContain('기억했습니다 · 스타벅스 센텀점은 거래처 미팅용');
    // 기억이 바뀌면 질문 화면의 기억 제안을 다시 읽게 한다
    expect(invalidateAll).toHaveBeenCalled();

    await click(button('지우기'));

    expect(api.memories.remove).toHaveBeenCalledWith('mem-1');
    expect(button('지우기')).toBeUndefined();
    expect(container.querySelector('.line-through')?.textContent).toContain('스타벅스 센텀점은 거래처 미팅용');
  });

  it('「기억한 것」은 모델을 부르지 않고 목록을 보인다', async () => {
    api.memories.list.mockResolvedValue([
    { id: 'mem-1', fact: '코레일은 전부 강의 출장', quote: '코레일은 전부 강의 출장이야', createdAt: '', updatedAt: '' }]
    );
    await mount();

    await click(button('기억한 것'));

    expect(api.assistant.chat).not.toHaveBeenCalled();
    expect(container.textContent).toContain('기억하고 있는 사실 1개입니다.');
    expect(container.textContent).toContain('코레일은 전부 강의 출장');
    expect(button('지우기')).toBeDefined();
  });
});
