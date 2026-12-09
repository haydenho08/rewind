/** Counts events and reports how many happened in the last second (sliding window). */
export class RateCounter {
  private times: number[] = [];

  hit(now = performance.now()): void {
    this.times.push(now);
    this.trim(now);
  }

  perSecond(now = performance.now()): number {
    this.trim(now);
    return this.times.length;
  }

  private trim(now: number): void {
    let i = 0;
    while (i < this.times.length && this.times[i]! < now - 1000) i++;
    if (i > 0) this.times.splice(0, i);
  }
}
