import { createApp } from 'vue';
import App from './App.vue';
// Fonts and icons are part of the build: the installer runs without internet access to font servers
import '@fontsource-variable/geist';
import '@fontsource-variable/geist-mono';
import '@mdi/font/css/materialdesignicons.css';
import 'vuetify/styles';
import './design/installer.scss';
import vuetify from './plugins/vuetify';

createApp(App).use(vuetify).mount('#app');
