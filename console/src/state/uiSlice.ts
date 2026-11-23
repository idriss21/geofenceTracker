import { createSlice, type PayloadAction } from '@reduxjs/toolkit';
import type { ZoneFeature } from '../api/types';

export interface UiState {
  selectedAssetId: string | null;
  /** True when the last viewport response was truncated (incomplete). */
  truncatedViewport: boolean;
  /** Alert id the resolve dialog is open for, or null. */
  resolveDialogFor: string | null;
  mapReady: boolean;
  /** Zones loaded (for the legend / membership table). */
  zonesLoaded: boolean;
  /** Static zone reference data, set once after load. */
  zones: ZoneFeature[];
}

const initialState: UiState = {
  selectedAssetId: null,
  truncatedViewport: false,
  resolveDialogFor: null,
  mapReady: false,
  zonesLoaded: false,
  zones: [],
};

const uiSlice = createSlice({
  name: 'ui',
  initialState,
  reducers: {
    selectAsset(s, action: PayloadAction<string | null>) {
      s.selectedAssetId = action.payload;
    },
    setTruncatedViewport(s, action: PayloadAction<boolean>) {
      s.truncatedViewport = action.payload;
    },
    openResolveDialog(s, action: PayloadAction<string>) {
      s.resolveDialogFor = action.payload;
    },
    closeResolveDialog(s) {
      s.resolveDialogFor = null;
    },
    setMapReady(s, action: PayloadAction<boolean>) {
      s.mapReady = action.payload;
    },
    setZonesLoaded(s, action: PayloadAction<boolean>) {
      s.zonesLoaded = action.payload;
    },
    setZones(s, action: PayloadAction<ZoneFeature[]>) {
      s.zones = action.payload;
      s.zonesLoaded = true;
    },
  },
});

export const {
  selectAsset,
  setTruncatedViewport,
  openResolveDialog,
  closeResolveDialog,
  setMapReady,
  setZonesLoaded,
  setZones,
} = uiSlice.actions;
export default uiSlice.reducer;
