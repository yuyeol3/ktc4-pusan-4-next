// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { VerdictGrid, type GridCell } from './VerdictGrid';
import { fitLayout, GRID_MAX } from './verdictCells';

vi.mock('./verdictCells', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./verdictCells')>();
  return { ...actual, fitLayout: vi.fn(actual.fitLayout) };
});

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const cells: GridCell[] = Array.from({ length: 30 }, (_, index) => ({
  key: `t${index}`,
  state: 'PENDING',
  date: '2026-07-01',
  tip: [`가맹점 ${index}`, '2026. 07. 01', '1,000원']
}));

const cell = (index: number) => document.querySelector(`[data-cell="${index}"]`) as HTMLElement;
const over = (element: Element) => act(() => {
  element.dispatchEvent(new MouseEvent('pointerover', { bubbles: true }));
});
const tooltip = () => document.querySelector('[role="tooltip"]');

describe('판정 칸 띠 말풍선', () => {
  let root: Root;

  beforeEach(async () => {
    document.body.innerHTML = '<div id="root"></div>';
    root = createRoot(document.getElementById('root') as HTMLElement);
    await act(async () => {
      root.render(<VerdictGrid cells={cells} fit />);
    });
  });

  afterEach(() => {
    act(() => root.unmount());
  });

  it('칸에 올리면 그 칸의 말풍선을 보이고, 띠를 떠나면 지운다', () => {
    over(cell(3));
    expect(tooltip()?.textContent).toContain('가맹점 3');

    over(cell(7));
    expect(tooltip()?.textContent).toContain('가맹점 7');

    // 브라우저가 띠 밖으로 나갈 때 보내는 차례: 칸의 pointerout(간 곳과 함께), 띠의 pointerleave
    act(() => {
      cell(7).dispatchEvent(new MouseEvent('pointerout', { bubbles: true, relatedTarget: document.body }));
      document.querySelector('[role="img"]')?.dispatchEvent(new MouseEvent('pointerleave'));
    });
    expect(tooltip()).toBeNull();
  });

  // matchMedia 가 없으면 움직임을 줄인 것으로 본다(useReducedMotion). 움직임을 보는 테스트만 줄이지 않은 것으로 둔다
  const motionAllowed = () => vi.stubGlobal('matchMedia', () => ({ matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn() }));
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('칸이 적으면 처음 그릴 때 칸마다 차례로 들어온다', async () => {
    motionAllowed();
    await act(async () => {
      root.render(<VerdictGrid key="small" cells={cells} animate />);
    });
    expect(document.querySelectorAll('.motion-safe\\:animate-cell')).toHaveLength(cells.length);
  });

  // 칸이 1만 개면 칸마다 움직임을 걸면 나타나는 순간 화면이 약 1초 멈췄다(합성 단계). 칸 사이 지연이 0.07ms 라 어차피 한꺼번에 들어온다
  it('칸이 GRID_MAX 보다 많으면 칸마다 움직이지 않고 띠가 한 번에 들어온다', async () => {
    motionAllowed();
    const many: GridCell[] = Array.from({ length: GRID_MAX + 1 }, (_, index) => ({ key: `m${index}`, state: 'PENDING', date: '2026-07-01' }));
    await act(async () => {
      root.render(<VerdictGrid key="many" cells={many} animate />);
    });
    expect(document.querySelectorAll('.motion-safe\\:animate-cell')).toHaveLength(0);
    expect(document.querySelector('[role="img"]')?.classList.contains('motion-safe:animate-enter')).toBe(true);
  });

  // 칸이 1만 개면 띠를 다시 그리는 데 프레임 두 개(약 34ms)가 걸린다. 휠로 내리면 커서 밑 칸이 계속 바뀌어 스크롤이 끊겼다
  it('칸을 옮겨 다녀도 띠를 다시 그리지 않는다', () => {
    vi.mocked(fitLayout).mockClear();
    over(cell(1));
    over(cell(2));
    over(cell(3));
    expect(tooltip()?.textContent).toContain('가맹점 3');
    expect(fitLayout).not.toHaveBeenCalled();
  });
});
