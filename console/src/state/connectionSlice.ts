import { createSlice, type PayloadAction } from '@reduxjs/toolkit';

export type ConnectionState = 'live' | 'reconnecting' | 'offline';

export interface ConnectionSliceState {
  state: ConnectionState;
  /** Epoch ms of the last transition to live. */
  lastLiveAt: number | null;
}

const initialState: ConnectionSliceState = {
  state: 'live',
  lastLiveAt: null,
};

const connectionSlice = createSlice({
  name: 'connection',
  initialState,
  reducers: {
    setLive(s) {
      s.state = 'live';
      s.lastLiveAt = Date.now();
    },
    setReconnecting(s) {
      s.state = 'reconnecting';
    },
    setOffline(s) {
      s.state = 'offline';
    },
    setConnectionState(s, action: PayloadAction<ConnectionState>) {
      s.state = action.payload;
      if (action.payload === 'live') s.lastLiveAt = Date.now();
    },
  },
});

export const { setLive, setReconnecting, setOffline, setConnectionState } =
  connectionSlice.actions;
export default connectionSlice.reducer;
