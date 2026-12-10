// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MemorySuggestion } from '../types/domain';
import { Questions } from './Questions';

// 질문 화면의 「말씀하신 내용으로 채울 수 있는 답」(agent-secretary.md 3.2)

const { api, session } = vi.hoisted(() => ({
  api: {
    questions: {
      grouped: vi.fn(),
      suggestions: vi.fn(),
      memorySuggestions: vi.fn(),
      respond: vi.fn(),
      respondBatch: vi.fn(),
      withdraw: vi.fn(),
      withdrawBatch: vi.fn()
    }
  },
  session: { batchId: 'batch-1', batchStatus: 'ready', reloadBatch: vi.fn() }
}));

vi.mock('../api', async () => ({
  api,
  useApi: (await vi.importActual<typeof import('../api/hooks')>('../api/hooks')).useApi,
  ApiRequestError: (await vi.importActual<typeof import('../api/contract')>('../api/contract')).ApiRequestError
}));
vi.mock('../components/AppShell', () => ({
  AppShell: ({ children }: { children: React.ReactNode }) => <>{children}</>
}));
vi.mock('../components/StepEyebrow', () => ({ StepEyebrow: () => null }));
vi.mock('../contexts/SessionContext', () => ({ useSession: () => session }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const group = (groupKey: string, merchant: string) =>
({ groupKey, factType: '용도', questionIds: [`q-${groupKey}`], merchant, count: 1, totalAmount: 6500 });

const SPECIFIC: MemorySuggestion = {
  memoryId: 'mem-1',
  fact: '스타벅스 센텀점은 거래처 미팅용',
  quote: '스타벅스 센텀점은 거의 거래처 미팅할 때만 가',
  code: 'CAFE_PURPOSE',
  questionText: '이 카페 결제는 어떤 용도였나요?',
  value: '업무미팅',
  broad: false,
  count: 2,
  totalAmount: 13000,
  groups: [group('tx:1', '스타벅스 센텀점'), group('tx:2', '스타벅스 센텀점')]
};
const BROAD: MemorySuggestion = {
  ...SPECIFIC,
  memoryId: 'mem-2',
  fact: '배달음식은 모두 본인이 먹는 것',
  quote: '배달음식은 다 내가 먹는 거야',
  code: 'DELIVERY_PURPOSE',
  questionText: '이 배달 주문은 어떤 용도였나요?',
  value: '개인',
  broad: true,
  count: 1,
  totalAmount: 6500,
  groups: [group('tx:3', '배달의민족')]
};

const page = { items: [], page: { number: 0, size: 15, totalElements: 0, totalPages: 1, hasNext: false }, unresolved: { count: 3, amount: 19500 } };

let container: HTMLDivElement;
let root: Root;

const mount = async () => {
  await act(async () => {
    root.render(
      <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <Questions />
      </MemoryRouter>
    );
  });
};

const button = (label: RegExp) =>
[...container.querySelectorAll('button')].find((element) => label.test(element.textContent ?? '')) as HTMLButtonElement;
const box = (id: string) => document.getElementById(`memory-${id}`) as HTMLInputElement;
const click = async (element: HTMLElement) => {
  await act(async () => {
    element.click();
  });
};

beforeEach(() => {
  vi.resetAllMocks();
  vi.useFakeTimers({ shouldAdvanceTime: true });
  api.questions.grouped.mockResolvedValue(page);
  api.questions.suggestions.mockResolvedValue({ items: [] });
  api.questions.memorySuggestions.mockResolvedValue([SPECIFIC, BROAD]);
  api.questions.respond.mockResolvedValue({ answeredCount: 1, factId: 'f', rejudgedTransactionCount: 1 });
  api.questions.respondBatch.mockResolvedValue({ answeredCount: 2, factIds: ['f1', 'f2'], rejudgedTransactionCount: 2 });
  api.questions.withdraw.mockResolvedValue({ withdrawnCount: 1, rejudgedTransactionCount: 1 });
  api.questions.withdrawBatch.mockResolvedValue({ withdrawnCount: 2, rejudgedTransactionCount: 2 });
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.useRealTimers();
});

describe('기억으로 채울 수 있는 답', () => {
  it('사용자의 말을 근거로 보이고, 종류 전체에 들어가는 답은 미리 고르지 않는다', async () => {
    await mount();

    expect(container.textContent).toContain('‘스타벅스 센텀점은 거의 거래처 미팅할 때만 가’라고 하셨습니다');
    expect(box('mem-1|CAFE_PURPOSE').checked).toBe(true);
    expect(box('mem-2|DELIVERY_PURPOSE').checked).toBe(false);
    expect(container.textContent).toContain('이 종류의 결제 전체에 들어갑니다');
    expect(button(/개 적용/).textContent).toBe('1개 적용');
  });

  it('전체 선택·전체 해제 버튼으로 넓은 규칙까지 한 번에 체크하고 해제한다', async () => {
    await mount();

    await click(button(/전체 선택/));
    expect(box('mem-1|CAFE_PURPOSE').checked).toBe(true);
    expect(box('mem-2|DELIVERY_PURPOSE').checked).toBe(true);
    expect(button(/개 적용/).textContent).toBe('2개 적용');

    await click(button(/전체 해제/));
    expect(box('mem-1|CAFE_PURPOSE').checked).toBe(false);
    expect(box('mem-2|DELIVERY_PURPOSE').checked).toBe(false);
    expect(button(/개 적용/).disabled).toBe(true);
  });

  it('고른 기억의 그룹을 묶음 응답 한 번으로 답하고, 되돌리면 그 답을 거둔다', async () => {
    await mount();

    await click(button(/개 적용/));

    expect(api.questions.respondBatch).toHaveBeenCalledWith({
      items: [
        { questionIds: ['q-tx:1'], answer: { value: '업무미팅' }, source: 'MEMORY', memoryId: 'mem-1' },
        { questionIds: ['q-tx:2'], answer: { value: '업무미팅' }, source: 'MEMORY', memoryId: 'mem-1' }
      ]
    });
    expect(container.textContent).toContain('말씀하신 내용으로 질문 2개에 답했습니다.');
    // 채운 제안은 목록에서 빠지고 넓은 규칙만 남는다
    expect(box('mem-1|CAFE_PURPOSE')).toBeNull();

    await act(async () => {
      vi.advanceTimersByTime(1000);
    });
    await click(button(/되돌리기/));

    expect(api.questions.withdrawBatch).toHaveBeenCalledWith({
      items: [{ questionIds: ['q-tx:1'] }, { questionIds: ['q-tx:2'] }]
    });
    expect(api.questions.memorySuggestions).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('되돌렸습니다.');
    expect(box('mem-1|CAFE_PURPOSE').checked).toBe(true);
  });

  it('기억 제안을 못 읽으면 칸 없이 그린다', async () => {
    api.questions.memorySuggestions.mockRejectedValue(new Error('503'));

    await mount();

    expect(container.textContent).not.toContain('말씀하신 내용으로 채울 수 있는 답');
  });
});
