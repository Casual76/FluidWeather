# Icone che seguono l'Account Pampa · rimandate

Tolte il 24/12/2026 dalla 2.2.0 (D-33): per il pubblico l'Account Pampa parte chiuso, e gli alias spostavano l'avvio da
`dev.pampa.fluidweather.MainActivity`, che è il componente della 2.1.3 e della 2.2.0-beta.1, a `.IconDefault`. Un launcher ricorda il
componente: a chi aggiorna la scorciatoia nella Home poteva sparire.

Le immagini sono ancora in `app/src/main/res` (`ic_launcher_tinted`, `ic_launcher_dark`, `ic_launcher_clear`, coi loro `_round`): nella build
finale le toglie R8, perché nessuno le usa.

**Per rimetterle** serve che l'icona di serie resti su `.MainActivity`, sempre accesa per chi non sceglie altro. `PampaAppIcons` dell'engine
oggi vuole un alias anche per `default`, quindi prima va chiesto all'engine un modo per dire che la famiglia di serie è l'activity stessa. Poi
si prova l'aggiornamento dalla versione pubblicata su un launcher vero, con la scorciatoia già nella Home.

Questo era il manifesto:

```xml
    <!--
        Famiglie d'icone Pampa Store (F10.8 / D-03): un solo alias acceso nel manifest (`default`);
        `PampaAppIcons` in `engine-account` accende la famiglia scelta nello Store quando l'app e'
        in sottofondo, senza mai lasciare il launcher senza icona.
    -->
    <activity-alias
        android:name=".IconDefault"
        android:enabled="true"
        android:exported="true"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:label="@string/app_name"
        android:targetActivity=".MainActivity">
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
      <meta-data
          android:name="dev.pampa.account.ICON_SET"
          android:value="default" />
    </activity-alias>
    <activity-alias
        android:name=".IconTinted"
        android:enabled="false"
        android:exported="true"
        android:icon="@mipmap/ic_launcher_tinted"
        android:roundIcon="@mipmap/ic_launcher_tinted_round"
        android:label="@string/app_name"
        android:targetActivity=".MainActivity">
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
      <meta-data
          android:name="dev.pampa.account.ICON_SET"
          android:value="tinted" />
    </activity-alias>
    <activity-alias
        android:name=".IconDark"
        android:enabled="false"
        android:exported="true"
        android:icon="@mipmap/ic_launcher_dark"
        android:roundIcon="@mipmap/ic_launcher_dark_round"
        android:label="@string/app_name"
        android:targetActivity=".MainActivity">
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
      <meta-data
          android:name="dev.pampa.account.ICON_SET"
          android:value="dark" />
    </activity-alias>
    <activity-alias
        android:name=".IconClear"
        android:enabled="false"
        android:exported="true"
        android:icon="@mipmap/ic_launcher_clear"
        android:roundIcon="@mipmap/ic_launcher_clear_round"
        android:label="@string/app_name"
        android:targetActivity=".MainActivity">
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
      <meta-data
          android:name="dev.pampa.account.ICON_SET"
          android:value="clear" />
    </activity-alias>
```

E la prova che li controllava, in `PampaEcosystemIntegrationTest`: quattro alias con `dev.pampa.account.ICON_SET` (`default`, `tinted`, `dark`,
`clear`) che puntano a `.MainActivity`, solo `default` acceso, `PampaAccount.icons(app).currentIconSet() == "default"`.
