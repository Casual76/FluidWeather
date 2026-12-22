package dev.pampa.fluidweather.core.weather

/** I nomi delle aree di avviso tedesche, e i comuni che si chiamano come una di loro senza starci dentro. */
internal object GermanAreas {

  /**
   * I nomi dell'elenco ufficiale del 13/11/2026, senza il tipo («Kreis», «Stadt»...). Solo i nomi: i confini non si
   * possono ridistribuire ([MeteoalarmAreas]). Leipzig e Rostock hanno la citta' e il circondario separati; manca Göttingen,
   * il cui circondario di oggi comprende anche l'area «Osterode am Harz»: il suo silenzio non basta.
   */
  const val NAMES: String = "Aachen, Ahrweiler, Aichach-Friedberg, Alb-Donau-Kreis, Altenburger Land, Altenkirchen, Altmarkkreis Salzwedel, " +
    "Altötting, Alzey-Worms, Amberg, Amberg-Sulzbach, Ammerland, Anhalt-Bitterfeld, Ansbach, Aschaffenburg, Augsburg, " +
    "Aurich - Binnenland, Aurich - Küste, Bad Dürkheim, Bad Kissingen, Bad Kreuznach, Bad Tölz-Wolfratshausen, " +
    "Baden-Baden, Bamberg, Barnim, Bautzen - Bergland, Bautzen - Tiefland, Bayreuth, Berchtesgadener Land, " +
    "Bergstraße, Berlin, Bernkastel-Wittlich, Biberach, Bielefeld, Birkenfeld, Bochum, Bodenseekreis, Bonn, Borken, " +
    "Bottrop, Böblingen, Börde, Brandenburg, Braunschweig, Breisgau-Hochschwarzwald, Bremen, Bremerhaven, " +
    "Burgenlandkreis, Calw, Celle, Cham, Chemnitz, Cloppenburg, Coburg, Cochem-Zell, Coesfeld, Cottbus, Cuxhaven - " +
    "Binnenland, Cuxhaven - Küste, Dachau, Dahme-Spreewald, Darmstadt, Darmstadt-Dieburg, Deggendorf, Delmenhorst, " +
    "Dessau-Roßlau, Diepholz, Dillingen a.d. Donau, Dingolfing-Landau, Dithmarschen - Binnenland, Dithmarschen - " +
    "Küste, Donau-Ries, Donnersbergkreis, Dortmund, Dresden, Duisburg, Düren, Düsseldorf, Ebersberg, Eichsfeld, " +
    "Eichstätt, Eifelkreis Bitburg-Prüm, Eisenach, Elbe von Hamburg bis Cuxhaven, Elbe Wesermündung, Elbe-Elster, " +
    "Emden, Emmendingen, Emsland, Ennepe-Ruhr-Kreis, Enzkreis, Erding, Erfurt, Erlangen, Erlangen-Höchstadt, " +
    "Erzgebirgskreis, Essen, Esslingen, Euskirchen, Flensburg, Flensburg bis Femarn, Forchheim, Frankenthal, " +
    "Frankfurt (Oder), Frankfurt am Main, Freiburg, Freising, Freudenstadt, Freyung-Grafenau, Friesland - Binnenland, " +
    "Friesland - Küste, Fulda, Fürstenfeldbruck, Fürth, Garmisch-Partenkirchen, Gelsenkirchen, Gera, Germersheim, " +
    "Gießen, Gifhorn, Goslar, Gotha, Göppingen, Görlitz - Bergland, Görlitz - Tiefland, Grafschaft " +
    "Bentheim, Greiz, Groß-Gerau, Günzburg, Gütersloh, Hagen, Halle (Saale), Hamburg, Hameln-Pyrmont, Hamm, Hannover, " +
    "Harburg, Harz - Bergland, Harz - Tiefland, Havelland, Haßberge, Heidekreis, Heidelberg, Heidenheim, Heilbronn, " +
    "Heinsberg, Helgoland, Helmstedt, Herford, Herne, Hersfeld-Rotenburg, Herzogtum Lauenburg, Hildburghausen, " +
    "Hildesheim, Hochsauerlandkreis, Hochtaunuskreis, Hof, Hohenlohekreis, Holzminden, Höxter, Ilm-Kreis, Ingolstadt, " +
    "Insel Borkum, Jena, Jerichower Land, Kaiserslautern, Karlsruhe, Kassel, Kaufbeuren, Kelheim, Kempten (Allgäu), " +
    "Kiel, Kitzingen, Kleve, Koblenz, Konstanz, Köln, Krefeld, Kronach, Kulmbach, Kusel, Kyffhäuserkreis, " +
    "Lahn-Dill-Kreis, Landau in der Pfalz, Landsberg am Lech, Landshut, Leer, Leverkusen, Lichtenfels, " +
    "Limburg-Weilburg, Lindau, Lippe, Lörrach, Ludwigsburg, Ludwigshafen, Ludwigslust-Parchim - Ost, " +
    "Ludwigslust-Parchim - West, Lübeck, Lüchow-Dannenberg, Lüneburg, Magdeburg, Main-Kinzig-Kreis, Main-Spessart, " +
    "Main-Tauber-Kreis, Main-Taunus-Kreis, Mainz, Mainz-Bingen, Mannheim, Mansfeld-Südharz, Marburg-Biedenkopf, " +
    "Mayen-Koblenz, Märkisch-Oderland, Märkischer Kreis, Mecklenburgische Seenplatte - Nord, Mecklenburgische " +
    "Seenplatte - Südost, Mecklenburgische Seenplatte - West, Meißen, Memmingen, Merzig-Wadern, Mettmann, Miesbach, " +
    "Miltenberg, Minden-Lübbecke, Mittelsachsen - Bergland, Mittelsachsen - Tiefland, Mönchengladbach, Mühldorf a. " +
    "Inn, Mülheim an der Ruhr, München, Münster, Neckar-Odenwald-Kreis, Neu-Ulm, Neuburg-Schrobenhausen, Neumarkt " +
    "i.d. OPf., Neumünster, Neunkirchen, Neustadt a.d. Aisch - Bad Windsheim, Neustadt a.d. Waldnaab, Neustadt an der " +
    "Weinstraße, Neuwied, Nienburg, Nordfriesland - Binnenland, Nordfriesland - Küste, Nordfrisische Küste, " +
    "Nordhausen, Nordsachsen - Nord, Nordsachsen - Süd, Nordwestmecklenburg - Binnenland, Nordwestmecklenburg - " +
    "Küste, Northeim, Nürnberg, Nürnberger Land, Oberallgäu, Oberbergischer Kreis, Oberhausen, Oberhavel, " +
    "Oberspreewald-Lausitz, Odenwaldkreis, Oder-Spree, Offenbach, Oldenburg, Olpe, Ortenaukreis, Osnabrück, " +
    "Ostalbkreis, Ostallgäu, Osterholz, Osterode am Harz, Ostfrisische Küste, Ostholstein - Binnenland, Ostholstein - " +
    "Küste, Ostprignitz-Ruppin, Östlich Fehmarn bis Rügen, Östlich Rügen, Paderborn, Passau, Peine, Pfaffenhofen a.d. " +
    "Ilm, Pforzheim, Pinneberg, Pirmasens, Plön - Binnenland, Plön - Küste, Potsdam, Potsdam-Mittelmark, Prignitz, " +
    "Rastatt, Ravensburg, Recklinghausen, Regen, Regensburg, Rems-Murr-Kreis, Remscheid, Rendsburg-Eckernförde - " +
    "Binnenland, Rendsburg-Eckernförde - Küste, Reutlingen, Rhein-Erft-Kreis, Rhein-Hunsrück-Kreis, Rhein-Kreis " +
    "Neuss, Rhein-Lahn-Kreis, Rhein-Neckar-Kreis, Rhein-Pfalz-Kreis, Rhein-Sieg-Kreis, Rheingau-Taunus-Kreis, " +
    "Rheinisch-Bergischer Kreis, Rhön-Grabfeld, Rosenheim, Rostock - Binnenland Nord, Rostock - Binnenland Süd, " +
    "Rostock - Küste, Rotenburg (Wümme), Roth, Rottal-Inn, Rottweil, Saale-Holzland-Kreis, Saale-Orla-Kreis, " +
    "Saalekreis, Saalfeld-Rudolstadt, Saarbrücken, Saarlouis, Saarpfalz-Kreis, Salzgitter, Salzlandkreis, Sächsische " +
    "Schweiz-Osterzgebirge - ostelbisches Bergland, Sächsische Schweiz-Osterzgebirge - Tiefland, Sächsische " +
    "Schweiz-Osterzgebirge - westelbisches Bergland, Schaumburg, Schleswig-Flensburg - Binnenland, " +
    "Schleswig-Flensburg - Küste, Schmalkalden-Meiningen, Schwabach, Schwalm-Eder-Kreis, Schwandorf, " +
    "Schwarzwald-Baar-Kreis, Schwäbisch Hall, Schweinfurt, Schwerin, Segeberg, Siegen-Wittgenstein, Sigmaringen, " +
    "Soest, Solingen, Sonneberg, Sömmerda, Speyer, Spree-Neiße, St. Wendel, Stade, Starnberg, Steinburg, Steinfurt, " +
    "Stendal, Stormarn, Straubing, Straubing-Bogen, Stuttgart, Suhl, Südliche Weinstraße, Südwestpfalz, " +
    "Teltow-Fläming, Tirschenreuth, Traunstein, Trier, Trier-Saarburg, Tuttlingen, Tübingen, Uckermark, Uelzen, Ulm, " +
    "Unna, Unstrut-Hainich-Kreis, Unterallgäu, Vechta, Verden, Viersen, Vogelsbergkreis, Vogtlandkreis - Bergland, " +
    "Vogtlandkreis - Tiefland, Vorpommern-Greifswald - Binnenland Nord, Vorpommern-Greifswald - Binnenland Süd, " +
    "Vorpommern-Greifswald - Küste Nord, Vorpommern-Greifswald - Küste Süd, Vorpommern-Rügen - Binnenland, " +
    "Vorpommern-Rügen - Insel Rügen, Vorpommern-Rügen - Küste, Vulkaneifel, Waldeck-Frankenberg, Waldshut, Warendorf, " +
    "Wartburgkreis, Weiden in der Oberpfalz, Weilheim-Schongau, Weimar, Weimarer Land, Weißenburg-Gunzenhausen, " +
    "Werra-Meissner-Kreis, Wesel, Wesermarsch - Binnenland, Wesermarsch - Küste, Westerwaldkreis, Wetteraukreis, " +
    "Wiesbaden, Wilhelmshaven, Wittenberg, Wittmund - Binnenland, Wittmund - Küste, Wolfenbüttel, Wolfsburg, Worms, " +
    "Wunsiedel, Wuppertal, Würzburg, Zollernalbkreis, Zweibrücken, Zwickau - Bergland, Zwickau - Tiefland" +
    ", Stadt Leipzig, Kreis Leipzig, Stadt Rostock"

  /** I comuni del vecchio circondario di Osterode, che per le allerte e' ancora un'area; per il resto sono di Göttingen dal 2016. */
  const val OSTERODE: String = "Bad Grund, Bad Lauterberg, Bad Sachsa, Elbingerode, Hattorf, Herzberg, Hörden, Osterode, Walkenried, Wulften"

  /**
   * I nomi d'area portati anche da un altro luogo, col centro (gradi) di quello vero: confronto fra l'elenco ufficiale e
   * GeoNames (geonames.org, CC BY 4.0) del 22/12/2026. Senza centro, nessun comune con quel nome e' la citta' dell'area.
   */
  const val TWINS: String = "Altenkirchen 50.7 7.6, Amberg 49.4 11.9, Ammerland, Ansbach 49.3 10.6, Augsburg 48.4 10.9, Bergstraße, Biberach " +
    "48.1 9.8, Birkenfeld 49.6 7.2, Borken 51.9 6.9, Brandenburg 52.4 12.6, Chemnitz 50.8 12.9, Düren 50.8 6.5, " +
    "Ebersberg 48.1 12.0, Eichstätt 48.9 11.2, Eisenach 51.0 10.3, Emden 53.4 7.2, Essen 51.5 7.0, Forchheim 49.7 " +
    "11.1, Frankenthal 49.5 8.4, Fürth 49.5 11.0, Gießen 50.6 8.7, Gotha 50.9 10.7, Göttingen 51.5 10.0, Hagen 51.4 " +
    "7.5, Hamm 51.7 7.8, Hannover 52.4 9.7, Harburg, Heidelberg 49.4 8.7, Heidenheim 48.7 10.2, Heilbronn 49.1 9.2, " +
    "Heinsberg 51.1 6.1, Hof 50.3 11.9, Ingolstadt 48.8 11.4, Karlsruhe 49.0 8.4, Kassel 51.3 9.5, Kleve 51.8 6.1, " +
    "Koblenz 50.4 7.6, Kusel 49.5 7.4, Leer 53.2 7.5, Lichtenfels 50.1 11.1, Lindau 47.5 9.7, Lippe, Ludwigsburg 48.9 " +
    "9.2, Ludwigshafen 49.5 8.4, Mannheim 49.5 8.5, Meißen 51.2 13.5, München 48.1 11.6, Münster 52.0 7.6, Neumünster " +
    "54.1 10.0, Neunkirchen 49.3 7.2, Nordhausen 51.5 10.8, Oberhausen 51.5 6.9, Offenbach 50.1 8.8, Oldenburg 53.1 " +
    "8.2, Olpe 51.0 7.8, Osterholz, Recklinghausen 51.6 7.2, Rosenheim 47.9 12.1, Roth 49.3 11.1, Schaumburg, " +
    "Schwerin 53.6 11.4, Sonneberg 50.4 11.2, Stade 53.6 9.5, Steinburg, Steinfurt 52.1 7.4, Ulm 48.4 10.0, Waldshut " +
    "47.6 8.2, Weimar 51.0 11.3, Wesel 51.7 6.6, Wittenberg 51.9 12.6, Wolfsburg 52.4 10.8"

  /** Quanto si estende al piu' una di queste citta' attorno al suo centro; l'omonimo piu' vicino sta a ventuno. */
  const val TWIN_RADIUS_KM: Double = 20.0
}
