import { useEffect, useState } from 'react';
import { useAppSelector } from '../state/store';
import { positionStore } from '../live/positionStore';
import { pointInGeometry } from '../map/geometry';
import type { ZoneFeature } from '../api/types';

interface Membership {
  zoneId: string;
  zoneName: string;
  zoneClass: string;
  assetIds: string[];
}

/**
 * A non-map, keyboard-accessible table of which assets are inside which zone,
 * computed in the browser from the loaded assets and the zone geometry. The
 * point-in-polygon test handles holes and multi-part zones. Computation runs on
 * a 2 s cadence (not on every position fix) so it does not fight the live map.
 */
export function ZoneMembershipTable(): JSX.Element {
  const zones = useAppSelector((s) => s.ui.zones);
  const [memberships, setMemberships] = useState<Membership[]>([]);

  useEffect(() => {
    const compute = (): void => {
      const assets = positionStore.all();
      const result: Membership[] = zones.map((z: ZoneFeature) => ({
        zoneId: z.properties.zoneId,
        zoneName: z.properties.name,
        zoneClass: z.properties.class,
        assetIds: [],
      }));
      const byZoneId = new Map(result.map((m) => [m.zoneId, m]));
      for (const a of assets) {
        for (const z of zones) {
          if (pointInGeometry(a.lon, a.lat, z.geometry)) {
            byZoneId.get(z.properties.zoneId)?.assetIds.push(a.assetId);
          }
        }
      }
      setMemberships(result);
    };
    compute();
    const timer = setInterval(compute, 2000);
    return () => clearInterval(timer);
  }, [zones]);

  if (zones.length === 0) return <></>;

  return (
    <section className="zone-membership" aria-label="Zone membership">
      <h2>Zone membership</h2>
      <table>
        <caption>Assets currently inside each zone (computed in the browser)</caption>
        <thead>
          <tr>
            <th scope="col">Zone</th>
            <th scope="col">Class</th>
            <th scope="col">Count</th>
            <th scope="col">Assets</th>
          </tr>
        </thead>
        <tbody>
          {memberships.map((m) => (
            <tr key={m.zoneId}>
              <th scope="row">
                {m.zoneId} · {m.zoneName}
              </th>
              <td>{m.zoneClass.toLowerCase()}</td>
              <td>{m.assetIds.length}</td>
              <td className="asset-chips">
                {m.assetIds.length === 0 ? (
                  <span className="muted">—</span>
                ) : (
                  m.assetIds.slice(0, 12).join(', ') +
                  (m.assetIds.length > 12 ? ` +${m.assetIds.length - 12} more` : '')
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
