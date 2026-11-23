import { describe, it, expect } from 'vitest';
import { normaliseLon, bboxFromBounds, pointInGeometry } from '../geometry';

describe('normaliseLon', () => {
  it('wraps values into [-180, 180)', () => {
    expect(normaliseLon(190)).toBeCloseTo(-170, 5);
    expect(normaliseLon(-190)).toBeCloseTo(170, 5);
    expect(normaliseLon(170)).toBeCloseTo(170, 5);
    expect(normaliseLon(360)).toBeCloseTo(0, 5);
  });
});

describe('bboxFromBounds', () => {
  it('builds a normal bbox', () => {
    const b = bboxFromBounds(10, 5, 20, 15);
    expect(b).toEqual({ minLon: 10, minLat: 5, maxLon: 20, maxLat: 15 });
  });

  it('flags antimeridian crossing with minLon > maxLon', () => {
    // west = 170, east = -170 → view crosses 180°.
    const b = bboxFromBounds(170, 5, -170, 15);
    expect(b.minLon).toBeCloseTo(170, 5);
    expect(b.maxLon).toBeCloseTo(-170, 5);
    expect(b.minLon).toBeGreaterThan(b.maxLon);
  });
});

describe('pointInGeometry', () => {
  const square: GeoJSON.Polygon = {
    type: 'Polygon',
    coordinates: [
      [
        [0, 0],
        [10, 0],
        [10, 10],
        [0, 10],
        [0, 0],
      ],
    ],
  };
  const squareWithHole: GeoJSON.Polygon = {
    type: 'Polygon',
    coordinates: [
      [
        [0, 0],
        [10, 0],
        [10, 10],
        [0, 10],
        [0, 0],
      ], // outer
      [
        [3, 3],
        [7, 3],
        [7, 7],
        [3, 7],
        [3, 3],
      ], // hole
    ],
  };
  const multi: GeoJSON.MultiPolygon = {
    type: 'MultiPolygon',
    coordinates: [
      square.coordinates,
      [
        [
          [100, 100],
          [110, 100],
          [110, 110],
          [100, 110],
          [100, 100],
        ],
      ],
    ],
  };

  it('detects a point inside a polygon', () => {
    expect(pointInGeometry(5, 5, square)).toBe(true);
  });

  it('rejects a point outside a polygon', () => {
    expect(pointInGeometry(15, 5, square)).toBe(false);
  });

  it('treats the hole as outside', () => {
    expect(pointInGeometry(5, 5, squareWithHole)).toBe(false);
    expect(pointInGeometry(1, 1, squareWithHole)).toBe(true);
  });

  it('handles multi-part zones', () => {
    expect(pointInGeometry(105, 105, multi)).toBe(true);
    expect(pointInGeometry(5, 5, multi)).toBe(true);
    expect(pointInGeometry(50, 50, multi)).toBe(false);
  });
});
