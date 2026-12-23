import { createVuetify } from 'vuetify';
import { en } from 'vuetify/locale';
import { aliases, mdi } from 'vuetify/iconsets/mdi';

// Colours and component defaults of the SLM UI (ui/src/customization/theme.ts and ui/src/app/vuetifyOptions.ts there)
const light = {
  dark: false,
  colors: {
    background: '#F5F9FB',
    surface: '#FFFFFF',
    'on-background': '#17262F',
    'on-surface': '#17262F',
    primary: '#004263',
    secondary: '#0A6FB3',
    accent: '#00A0E3',
    error: '#B42318',
    warning: '#8F5200',
    info: '#0A6FB3',
    success: '#15703A',
    heading: '#004263',
    muted: '#526570',
    line: '#DCE7EC',
    navigation: '#004263'
  }
};

const dark = {
  dark: true,
  colors: {
    background: '#0C161D',
    surface: '#13222C',
    'on-background': '#E6EFF4',
    'on-surface': '#E6EFF4',
    // Knob of a switch
    'surface-bright': '#E6EFF4',
    primary: '#00A0E3',
    'on-primary': '#04202E',
    secondary: '#5CC4F0',
    'on-secondary': '#04202E',
    accent: '#00A0E3',
    error: '#FF9D90',
    'on-error': '#33100C',
    warning: '#F3B765',
    'on-warning': '#2E1D05',
    info: '#5CC4F0',
    'on-info': '#04202E',
    success: '#6FD394',
    'on-success': '#07260F',
    heading: '#E6F5FC',
    muted: '#9DB1BD',
    line: '#263B48',
    navigation: '#052A3D'
  }
};

const FIELD = { variant: 'outlined', density: 'comfortable', color: 'secondary' } as const;

export default createVuetify({
  // The only icon with a function inside a field shows or hides a password
  locale: { messages: { en: { ...en, input: { ...en.input, appendAction: 'Show or hide: {0}' } } } },
  // "system": light or dark as set in the operating system
  theme: { defaultTheme: 'system', themes: { light, dark } },
  defaults: {
    VBtn: { variant: 'flat', rounded: 'lg' },
    VCard: { elevation: 0, border: true, rounded: 'lg' },
    VTextField: FIELD,
    VSelect: FIELD,
    VSwitch: { color: 'secondary', inset: true },
    VChip: { size: 'small', rounded: 'pill' },
    VAlert: { variant: 'tonal', rounded: 'lg' }
  },
  icons: { defaultSet: 'mdi', aliases, sets: { mdi } }
});
